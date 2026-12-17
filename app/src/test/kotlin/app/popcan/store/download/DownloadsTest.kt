package app.popcan.store.download

import app.popcan.store.play.DeliveryPlan
import app.popcan.store.play.FileKind
import app.popcan.store.play.OfferedFile
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val content = ByteArray(300_000) { (it * 31).toByte() }
    private val requests = CopyOnWriteArrayList<Request>()
    private val root by lazy { File(folder.root, "staging") }

    private class Answer(
        val code: Int = 200,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val breakAfter: Long = Long.MAX_VALUE,
        val length: Long = body.size.toLong(),
    )

    private fun hex(algorithm: String, bytes: ByteArray) =
        MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

    private fun client(answer: (Request) -> Answer) = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            requests += chain.request()
            val a = answer(chain.request())
            val source = object : ForwardingSource(Buffer().write(a.body)) {
                var seen = 0L

                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (seen >= a.breakAfter) throw IOException("reset")
                    return super.read(sink, minOf(byteCount, a.breakAfter - seen)).also { if (it > 0) seen += it }
                }
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(a.code)
                .message("x")
                .apply { a.headers.forEach(::header) }
                .body(source.buffer().asResponseBody(null, a.length))
                .build()
        },
    ).build()

    private fun plan(size: Long = content.size.toLong(), sha256: String = hex("SHA-256", content), obb: Boolean = false) = DeliveryPlan.of(
        "com.example.one",
        emptyList(),
        listOfNotNull(
            OfferedFile("base.apk", FileKind.BASE, "https://play.googleapis.com/base", size, sha256, ""),
            if (obb) OfferedFile("main.1.com.example.one.obb", FileKind.OBB, "https://play.googleapis.com/obb", size, "", hex("SHA-1", content)) else null,
        ),
    )

    private fun fetch(plan: DeliveryPlan = plan(), answer: (Request) -> Answer): File {
        val target = File(folder.root, "file-${requests.size}-${System.nanoTime()}")
        Fetcher(client(answer)) {}.fetch(plan.files[0], target, Cancellation()) {}
        return target
    }

    private fun refused(code: ErrorCode, plan: DeliveryPlan = plan(), answer: (Request) -> Answer) {
        val e = assertThrows(StoreException::class.java) { fetch(plan, answer) }
        assertEquals(code, e.code)
    }

    @Test
    fun followsRedirectsInsideGoogleOnly() {
        val file = fetch {
            if (it.url.host == "play.googleapis.com") Answer(302, headers = mapOf("Location" to "https://r1.gvt1.com/x")) else Answer(body = content)
        }
        assertArrayEquals(content, file.readBytes())
        for (location in listOf("http://r1.gvt1.com/x", "https://example.com/x", "file:///data/x", "https://127.0.0.1/x")) {
            requests.clear()
            refused(ErrorCode.UPSTREAM) { Answer(302, headers = mapOf("Location" to location)) }
            assertEquals(1, requests.size)
        }
        requests.clear()
        refused(ErrorCode.UPSTREAM) { Answer(302, headers = mapOf("Location" to "/again")) }
        assertEquals(6, requests.size)
    }

    @Test
    fun resumesOnlyOnAnExactRange() {
        var calls = 0
        val file = fetch {
            if (calls++ == 0) {
                Answer(body = content, breakAfter = 100_000)
            } else {
                val from = it.header("Range")!!.removePrefix("bytes=").removeSuffix("-").toInt()
                Answer(206, content.copyOfRange(from, content.size), mapOf("Content-Range" to "bytes $from-${content.size - 1}/${content.size}"))
            }
        }
        assertEquals(2, requests.size)
        assertArrayEquals(content, file.readBytes())

        calls = 0
        refused(ErrorCode.INTEGRITY) {
            if (calls++ == 0) Answer(body = content, breakAfter = 100_000) else Answer(206, content, mapOf("Content-Range" to "bytes 0-9/10"))
        }
    }

    @Test
    fun startsAgainWhenTheServerIgnoresTheRange() {
        var calls = 0
        val file = fetch { Answer(body = content, breakAfter = if (calls++ == 0) 100_000 else Long.MAX_VALUE) }
        assertArrayEquals(content, file.readBytes())
    }

    @Test
    fun refusesWrongSizesAndHashes() {
        refused(ErrorCode.INTEGRITY, plan(sha256 = "0".repeat(64))) { Answer(body = content) }
        refused(ErrorCode.INTEGRITY, plan(size = 10)) { Answer(body = content) }
        refused(ErrorCode.INTEGRITY, plan(size = 10)) { Answer(body = content, length = -1) }
        refused(ErrorCode.INTEGRITY) { Answer(body = content.also { }.copyOf().also { it[5] = 1 }) }
        refused(ErrorCode.NETWORK) { Answer(body = content.copyOf(10), length = -1) }
        refused(ErrorCode.UPSTREAM) { Answer(body = content, headers = mapOf("Content-Encoding" to "gzip")) }
        refused(ErrorCode.NOT_FOUND) { Answer(404) }
        refused(ErrorCode.NETWORK) { Answer(503) }
    }

    @Test
    fun neverWritesOverAnExistingFileOrThroughALink() {
        val outside = folder.newFile("outside")
        val link = File(folder.root, "link")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        for (target in listOf(outside, link)) {
            val e = assertThrows(StoreException::class.java) {
                Fetcher(client { Answer(body = content) }) {}.fetch(plan().files[0], target, Cancellation()) {}
            }
            assertEquals(ErrorCode.STORAGE, e.code)
        }
        assertEquals(0, outside.length())
    }

    @Test
    fun stagingStaysInItsFolder() {
        val staging = Staging(root) { Long.MAX_VALUE }
        for (id in listOf("", "..", "../${"a".repeat(29)}", "a".repeat(31), "A".repeat(32))) {
            assertThrows(IllegalArgumentException::class.java) { staging.prepare(id, 1, 1) }
            assertThrows(IllegalArgumentException::class.java) { staging.remove(id) }
        }
        val id = "a".repeat(32)
        val files = staging.prepare(id, 1, 2)
        assertEquals(listOf("0.part", "1.part"), files.map { it.name })
        assertTrue(files.all { it.parentFile == File(root, id) })
        assertThrows(StoreException::class.java) { staging.prepare(id, 1, 1) }
        val outside = folder.newFolder("outside")
        File(outside, "keep").writeText("x")
        Files.createSymbolicLink(File(root, "b".repeat(32)).toPath(), outside.toPath())
        staging.wipe()
        assertTrue(root.listFiles().isNullOrEmpty())
        assertTrue(File(outside, "keep").exists())
        assertThrows(StoreException::class.java) { Staging(root) { Staging.RESERVE_BYTES }.prepare(id, 1, 1) }
    }

    private inner class Harness(answer: (Request) -> Answer) {
        val events = CopyOnWriteArrayList<JsonObject>()
        val final = CountDownLatch(1)
        var time = 0L
        val downloads = Downloads(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            Staging(root) { Long.MAX_VALUE },
            Fetcher(client(answer)) {},
        ) { time }

        fun start(resolve: suspend () -> DeliveryPlan) = downloads.start("com.example.one", 1, { event ->
            events += event
            if (event.state() in setOf("ready", "failed", "cancelled")) final.countDown()
        }, resolve).getValue("download").jsonPrimitive.content

        fun await() = assertTrue(final.await(10, TimeUnit.SECONDS))

        fun awaitClean() {
            val deadline = System.nanoTime() + 10_000_000_000
            while (!root.listFiles().isNullOrEmpty() && System.nanoTime() < deadline) Thread.onSpinWait()
            assertTrue(root.listFiles().isNullOrEmpty())
        }
    }

    private fun JsonObject.state() = getValue("state").jsonPrimitive.content

    private fun code(block: () -> Unit) = assertThrows(StoreException::class.java) { block() }.code

    @Test
    fun downloadsEveryFileAndReleasesThem() {
        val h = Harness { Answer(body = content) }
        val id = h.start { plan(obb = true) }
        h.await()
        val status = h.downloads.status(id)
        assertEquals("ready", status.state())
        assertEquals(listOf("base", "obb"), status.getValue("files").jsonArray.map { it.jsonObject.getValue("kind").jsonPrimitive.content })
        assertFalse(root.path in status.toString())
        assertArrayEquals(content, h.downloads.open(id, 1).readBytes())
        assertEquals(ErrorCode.UNKNOWN_DOWNLOAD, code { h.downloads.open(id, 2) })
        assertEquals("ready", h.downloads.cancel(id).state())
        h.downloads.release(id)
        h.awaitClean()
        assertEquals(ErrorCode.UNKNOWN_DOWNLOAD, code { h.downloads.status(id) })
    }

    @Test
    fun failedDownloadLeavesNothing() {
        val h = Harness { if (it.url.encodedPath == "/obb") Answer(404) else Answer(body = content) }
        val id = h.start { plan(obb = true) }
        h.await()
        h.awaitClean()
        assertEquals("failed", h.downloads.status(id).state())
        assertEquals("not_found", h.downloads.status(id).getValue("error").jsonPrimitive.content)
        assertEquals(ErrorCode.UNKNOWN_DOWNLOAD, code { h.downloads.open(id, 0) })
    }

    @Test
    fun cancelStopsARunningDownload() {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val h = Harness {
            started.countDown()
            proceed.await(10, TimeUnit.SECONDS)
            Answer(body = content)
        }
        val id = h.start { plan() }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        assertEquals("cancelled", h.downloads.cancel(id).state())
        proceed.countDown()
        h.awaitClean()
        assertEquals("cancelled", h.downloads.status(id).state())
        assertEquals(1, h.events.count { it.state() == "cancelled" })
    }

    @Test
    fun downloadsAreCapped() {
        val h = Harness { Answer(body = content) }
        val hold = CompletableDeferred<Unit>()
        val ids = List(Downloads.MAX_DOWNLOADS) { h.start { hold.await(); plan() } }
        assertEquals(ErrorCode.BUSY, code { h.start { plan() } })
        h.downloads.cancel(ids[3])
        h.start { plan() }
        assertEquals(ErrorCode.UNKNOWN_DOWNLOAD, code { h.downloads.status(ids[3]) })
        h.downloads.close()
        h.awaitClean()
        assertEquals(ErrorCode.UNKNOWN_DOWNLOAD, code { h.downloads.status(ids[0]) })
    }

    @Test
    fun progressIsPaced() {
        val h = Harness { Answer(body = content) }
        h.start { plan() }
        h.await()
        assertEquals(1, h.events.count { it.state() == "downloading" && it.getValue("received").jsonPrimitive.content != "0" })
    }
}
