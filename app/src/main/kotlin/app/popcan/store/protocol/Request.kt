package app.popcan.store.protocol

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class Mode(val wire: String) {
    NONE("none"),
    ANONYMOUS("anonymous"),
    MICROG("microg"),
    MANUAL("manual"),
    ;

    companion object {
        fun of(wire: String): Mode? = entries.firstOrNull { it.wire == wire }
    }
}

enum class ReviewSort(val wire: String) {
    HELPFUL("helpful"),
    NEWEST("newest"),
    ;

    companion object {
        fun of(wire: String): ReviewSort? = entries.firstOrNull { it.wire == wire }
    }
}

sealed interface Call {
    data object Hello : Call
    data object AuthStatus : Call
    data class AuthSelect(val mode: Mode, val account: String?, val signIn: Boolean) : Call
    data class Search(val query: String, val page: String?) : Call
    data class Details(val packages: List<String>) : Call
    data class Reviews(val packageName: String, val sort: ReviewSort, val page: String?) : Call
    data class Download(val packageName: String, val versionCode: Long, val installedCertSha1: String?) : Call
    data class DownloadStatus(val download: String) : Call
    data class DownloadCancel(val download: String) : Call
    data class DownloadOpen(val download: String, val file: Int) : Call
    data class DownloadRelease(val download: String) : Call

    companion object {
        val METHODS = listOf(
            "hello",
            "auth.status",
            "auth.select",
            "search",
            "details",
            "reviews",
            "download",
            "download.status",
            "download.cancel",
            "download.open",
            "download.release",
        )
    }
}

class Request(val id: String, val call: Call)

class RequestException(val id: String?, val code: ErrorCode) : Exception(code.message)

object RequestDecoder {
    fun decode(bytes: ByteArray): Request {
        if (bytes.size > Protocol.MAX_REQUEST_BYTES) throw RequestException(null, ErrorCode.INVALID_REQUEST)
        val root = parse(bytes) ?: throw RequestException(null, ErrorCode.INVALID_REQUEST)
        val id = (root["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(Names::isId)
            ?: throw RequestException(null, ErrorCode.INVALID_REQUEST)
        if (root.whole("v") != Protocol.VERSION.toLong()) throw RequestException(id, ErrorCode.UNSUPPORTED_VERSION)
        val method = (root["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val params = root["params"] ?: JsonObject(emptyMap())
        if (method == null || params !is JsonObject || !KEYS.containsAll(root.keys)) {
            throw RequestException(id, ErrorCode.INVALID_REQUEST)
        }
        if (method !in Call.METHODS) throw RequestException(id, ErrorCode.UNKNOWN_METHOD)
        val call = call(method, params) ?: throw RequestException(id, ErrorCode.INVALID_REQUEST)
        return Request(id, call)
    }

    private val KEYS = setOf("v", "id", "method", "params")

    private fun parse(bytes: ByteArray): JsonObject? {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        if (!shallow(text)) return null
        return try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
    }

    private fun shallow(text: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (c in text) {
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '{' || c == '[' -> if (++depth > Protocol.MAX_DEPTH) return false
                c == '}' || c == ']' -> depth--
            }
        }
        return true
    }

    private fun call(method: String, p: JsonObject): Call? = when (method) {
        "hello" -> p.only { Call.Hello }
        "auth.status" -> p.only { Call.AuthStatus }
        "auth.select" -> p.only("mode", "account", "signIn") { select(p) }
        "search" -> p.only("query", "page") {
            val query = p.text("query")?.takeIf(Names::isQuery)
            val page = p.optional("page") { p.text(it)?.takeIf(Names::isPageToken) }
            if (query == null || page == null) null else Call.Search(query, page.value)
        }
        "details" -> p.only("packages") {
            val packages = (p["packages"] as? JsonArray)
                ?.takeIf { it.size in 1..Protocol.MAX_PACKAGES }
                ?.map { item -> item.string()?.takeIf(Names::isPackage) ?: return@only null }
            packages?.let { Call.Details(it.distinct()) }
        }
        "reviews" -> p.only("package", "sort", "page") {
            val name = p.text("package")?.takeIf(Names::isPackage)
            val sort = p.optional("sort") { p.text(it)?.let(ReviewSort::of) }
            val page = p.optional("page") { p.text(it)?.takeIf(Names::isPageToken) }
            if (name == null || sort == null || page == null) null else Call.Reviews(name, sort.value ?: ReviewSort.HELPFUL, page.value)
        }
        "download" -> p.only("package", "versionCode", "installedCertSha1") {
            val name = p.text("package")?.takeIf(Names::isPackage)
            val version = p.whole("versionCode")?.takeIf { it > 0 }
            val cert = p.optional("installedCertSha1") { key -> p.text(key)?.takeIf { Names.isHex(it, 40) } }
            if (name == null || version == null || cert == null) null else Call.Download(name, version, cert.value)
        }
        "download.status" -> p.only("download") { p.download()?.let(Call::DownloadStatus) }
        "download.cancel" -> p.only("download") { p.download()?.let(Call::DownloadCancel) }
        "download.release" -> p.only("download") { p.download()?.let(Call::DownloadRelease) }
        "download.open" -> p.only("download", "file") {
            val id = p.download()
            val file = p.whole("file")?.takeIf { it in 0..<1024 }
            if (id == null || file == null) null else Call.DownloadOpen(id, file.toInt())
        }
        else -> null
    }

    private fun select(p: JsonObject): Call? {
        val mode = p.text("mode")?.let(Mode::of) ?: return null
        val account = p.optional("account") { p.text(it)?.takeIf(Names::isEmail) } ?: return null
        val signIn = p.optional("signIn") { p.flag(it) } ?: return null
        val named = mode == Mode.MICROG || mode == Mode.MANUAL
        if (account.value != null && !named) return null
        if (signIn.value != null && mode != Mode.MANUAL) return null
        return Call.AuthSelect(mode, account.value, signIn.value ?: false)
    }

    private class Optional<T>(val value: T?)

    private fun <T> JsonObject.optional(key: String, read: (String) -> T?): Optional<T>? =
        if (key !in this) Optional(null) else read(key)?.let { Optional(it) }

    private inline fun JsonObject.only(vararg keys: String, read: () -> Call?): Call? =
        if (this.keys.all { it in keys }) read() else null

    private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.text(key: String): String? = this[key].string()

    private fun JsonObject.download(): String? = text("download")?.takeIf { Names.isHex(it, 32) }

    private fun JsonObject.flag(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

    private fun JsonObject.whole(key: String): Long? {
        val raw = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content ?: return null
        if (raw.length !in 1..19 || raw.any { it !in '0'..'9' }) return null
        return raw.toLongOrNull()
    }
}
