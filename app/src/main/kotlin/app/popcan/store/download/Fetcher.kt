package app.popcan.store.download

import app.popcan.store.play.DownloadUrls
import app.popcan.store.play.PlannedFile
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class Cancellation {
    @Volatile
    var isCancelled = false
        private set
    private var call: Call? = null

    @Synchronized
    fun cancel() {
        isCancelled = true
        call?.cancel()
    }

    @Synchronized
    fun track(next: Call): Call {
        call = next
        if (isCancelled) next.cancel()
        return next
    }

    fun check() {
        if (isCancelled) throw StoreException(ErrorCode.CANCELLED)
    }
}

class Fetcher(private val client: OkHttpClient, private val pause: (Int) -> Unit) {
    private class WriteFailed(cause: IOException) : IOException(cause)

    fun fetch(file: PlannedFile, target: File, cancellation: Cancellation, progress: (Long) -> Unit) {
        try {
            FileChannel.open(
                target.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS,
            ).use { channel -> attempts(file, channel, cancellation, progress) }
        } catch (_: IOException) {
            cancellation.check()
            throw StoreException(ErrorCode.STORAGE)
        }
    }

    private fun attempts(file: PlannedFile, channel: FileChannel, cancellation: Cancellation, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance(file.hash.algorithm)
        val out = Channels.newOutputStream(channel)
        var offset = 0L
        var failures = 0
        while (true) {
            cancellation.check()
            val before = offset
            try {
                open(file, offset, cancellation).use { response ->
                    if (response.code == 200 && offset > 0) {
                        channel.truncate(0)
                        channel.position(0)
                        digest.reset()
                        offset = 0
                    }
                    copy(response, file.size, offset, digest, out, cancellation) {
                        offset = it
                        progress(it)
                    }
                }
                break
            } catch (e: WriteFailed) {
                throw e
            } catch (_: IOException) {
                cancellation.check()
                if (offset > before) failures = 0
                if (++failures > MAX_FAILURES) throw StoreException(ErrorCode.NETWORK)
                pause(failures)
            }
        }
        channel.force(true)
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (offset != file.size || channel.size() != file.size || actual != file.hash.hex) {
            throw StoreException(ErrorCode.INTEGRITY)
        }
    }

    private fun copy(
        response: Response,
        size: Long,
        start: Long,
        digest: MessageDigest,
        out: OutputStream,
        cancellation: Cancellation,
        progress: (Long) -> Unit,
    ) {
        var offset = start
        val declared = response.body.contentLength()
        if (declared != -1L && declared != size - start) throw StoreException(ErrorCode.INTEGRITY)
        val input = response.body.byteStream()
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            cancellation.check()
            val read = input.read(buffer)
            if (read < 0) break
            if (read > size - offset) throw StoreException(ErrorCode.INTEGRITY)
            try {
                out.write(buffer, 0, read)
            } catch (e: IOException) {
                throw WriteFailed(e)
            }
            digest.update(buffer, 0, read)
            offset += read
            progress(offset)
        }
        if (offset < size) throw IOException("the file ended early")
    }

    private fun open(file: PlannedFile, offset: Long, cancellation: Cancellation): Response {
        var url = file.url
        repeat(MAX_REDIRECTS + 1) {
            val request = Request.Builder()
                .url(DownloadUrls.require(url))
                .header("Accept-Encoding", "identity")
                .apply { if (offset > 0) header("Range", "bytes=$offset-") }
                .build()
            val response = cancellation.track(client.newCall(request)).execute()
            when (response.code) {
                301, 302, 303, 307, 308 -> {
                    val next = response.header("Location")?.let(request.url::resolve)?.toString()
                    response.close()
                    url = next ?: throw StoreException(ErrorCode.UPSTREAM)
                }
                else -> return accept(response, file, offset)
            }
        }
        throw StoreException(ErrorCode.UPSTREAM)
    }

    private fun accept(response: Response, file: PlannedFile, offset: Long): Response {
        val failure = when {
            response.code in 500..599 || response.code == 429 -> {
                response.close()
                throw IOException("the server is busy")
            }
            (response.header("Content-Encoding") ?: "identity") != "identity" -> ErrorCode.UPSTREAM
            response.code == 200 -> null
            response.code == 206 && offset > 0 ->
                if (response.header("Content-Range") == "bytes $offset-${file.size - 1}/${file.size}") null else ErrorCode.INTEGRITY
            response.code == 403 || response.code == 404 || response.code == 410 -> ErrorCode.NOT_FOUND
            else -> ErrorCode.UPSTREAM
        }
        if (failure != null) {
            response.close()
            throw StoreException(failure)
        }
        return response
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val MAX_REDIRECTS = 5
        const val MAX_FAILURES = 4
    }
}
