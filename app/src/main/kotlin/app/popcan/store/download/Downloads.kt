package app.popcan.store.download

import app.popcan.store.play.DeliveryPlan
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

enum class DownloadState(val wire: String, val isFinal: Boolean) {
    QUEUED("queued", false),
    RESOLVING("resolving", false),
    DOWNLOADING("downloading", false),
    READY("ready", true),
    FAILED("failed", true),
    CANCELLED("cancelled", true),
}

fun interface DownloadListener {
    fun changed(status: JsonObject)
}

class Downloads(
    private val scope: CoroutineScope,
    private val staging: Staging,
    private val fetcher: Fetcher,
    private val clock: () -> Long,
) {
    private class Record(
        val id: String,
        val packageName: String,
        val versionCode: Long,
        val listener: DownloadListener,
    ) {
        val cancellation = Cancellation()
        var state = DownloadState.QUEUED
        var error: ErrorCode? = null
        var plan: DeliveryPlan? = null
        var files: List<File> = emptyList()
        var received = 0L
        var reported = Long.MIN_VALUE
        var job: Job? = null
    }

    private val records = LinkedHashMap<String, Record>()
    private val worker = Mutex()
    private val random = SecureRandom()

    fun start(
        packageName: String,
        versionCode: Long,
        listener: DownloadListener,
        resolve: suspend () -> DeliveryPlan,
    ): JsonObject {
        val record: Record
        val status: JsonObject
        synchronized(records) {
            if (records.size >= MAX_DOWNLOADS) {
                val stale = records.values.firstOrNull { it.state.isFinal && it.state != DownloadState.READY }
                    ?: throw StoreException(ErrorCode.BUSY)
                records.remove(stale.id)
            }
            record = Record(newId(), packageName, versionCode, listener)
            records[record.id] = record
            status = describe(record, false)
        }
        record.job = scope.launch { worker.withLock { run(record, resolve) } }
        return status
    }

    fun status(id: String): JsonObject = synchronized(records) { describe(find(id), true) }

    fun cancel(id: String): JsonObject {
        val record = synchronized(records) { find(id) }
        stop(record)
        return status(id)
    }

    fun open(id: String, index: Int): File = synchronized(records) {
        val record = find(id)
        if (record.state != DownloadState.READY) throw StoreException(ErrorCode.UNKNOWN_DOWNLOAD)
        record.files.getOrNull(index) ?: throw StoreException(ErrorCode.UNKNOWN_DOWNLOAD)
    }

    fun release(id: String) {
        val record = synchronized(records) { find(id) }
        stop(record)
        synchronized(records) {
            records.remove(id)
            if (record.state == DownloadState.READY) staging.remove(id)
        }
    }

    fun cancelUnfinished() {
        val running = synchronized(records) { records.values.filter { !it.state.isFinal } }
        running.forEach(::stop)
    }

    fun close() {
        val all = synchronized(records) { records.values.toList().also { records.clear() } }
        all.forEach(::stop)
        staging.wipe()
    }

    private fun stop(record: Record) {
        val changed = synchronized(records) {
            if (record.state.isFinal) return
            record.state = DownloadState.CANCELLED
            record.error = ErrorCode.CANCELLED
            describe(record, false)
        }
        record.cancellation.cancel()
        record.job?.cancel()
        record.listener.changed(changed)
    }

    private suspend fun run(record: Record, resolve: suspend () -> DeliveryPlan) {
        var ready = false
        try {
            if (!advance(record) { state = DownloadState.RESOLVING }) return
            val plan = resolve()
            val targets = staging.prepare(record.id, plan.total, plan.files.size)
            if (!advance(record) {
                    this.plan = plan
                    files = targets
                    state = DownloadState.DOWNLOADING
                }
            ) {
                return
            }
            var done = 0L
            plan.files.forEachIndexed { i, file ->
                fetcher.fetch(file, targets[i], record.cancellation) { received -> progress(record, done + received) }
                done += file.size
            }
            ready = advance(record) { state = DownloadState.READY }
        } catch (e: CancellationException) {
            stop(record)
            throw e
        } catch (e: Exception) {
            val code = (e as? StoreException)?.code ?: ErrorCode.INTERNAL
            advance(record) {
                state = DownloadState.FAILED
                error = code
            }
        } finally {
            val kept = synchronized(records) { ready && records[record.id] === record }
            if (!kept) staging.remove(record.id)
        }
    }

    private fun advance(record: Record, change: Record.() -> Unit): Boolean {
        val changed = synchronized(records) {
            if (record.state.isFinal) return false
            record.change()
            describe(record, false)
        }
        record.listener.changed(changed)
        return true
    }

    private fun progress(record: Record, received: Long) {
        val changed = synchronized(records) {
            if (record.state.isFinal) return
            record.received = received
            val now = clock()
            if (record.reported != Long.MIN_VALUE && now - record.reported < REPORT_MILLIS) return
            record.reported = now
            describe(record, false)
        }
        record.listener.changed(changed)
    }

    private fun find(id: String): Record = records[id] ?: throw StoreException(ErrorCode.UNKNOWN_DOWNLOAD)

    private fun describe(record: Record, files: Boolean): JsonObject = buildJsonObject {
        put("download", JsonPrimitive(record.id))
        put("package", JsonPrimitive(record.packageName))
        put("versionCode", JsonPrimitive(record.versionCode))
        put("state", JsonPrimitive(record.state.wire))
        put("received", JsonPrimitive(record.received))
        put("total", JsonPrimitive(record.plan?.total ?: 0))
        record.error?.let { put("error", JsonPrimitive(it.wire)) }
        val plan = record.plan
        if (files && plan != null) {
            put(
                "files",
                JsonArray(
                    plan.files.mapIndexed { i, file ->
                        buildJsonObject {
                            put("file", JsonPrimitive(i))
                            put("name", JsonPrimitive(file.name))
                            put("kind", JsonPrimitive(file.kind.wire))
                            put("size", JsonPrimitive(file.size))
                            put(if (file.hash.algorithm == "SHA-256") "sha256" else "sha1", JsonPrimitive(file.hash.hex))
                        }
                    },
                ),
            )
        }
    }

    private fun newId(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_DOWNLOADS = 4
        const val REPORT_MILLIS = 500L
    }
}
