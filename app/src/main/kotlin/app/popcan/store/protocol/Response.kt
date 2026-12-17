package app.popcan.store.protocol

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

object ResponseEncoder {
    fun result(id: String, result: JsonObject): ByteArray {
        val bytes = envelope(id) { put("result", result) }
        return if (bytes.size <= Protocol.MAX_RESPONSE_BYTES) bytes else error(id, ErrorCode.TOO_LARGE)
    }

    fun error(id: String?, code: ErrorCode): ByteArray = envelope(id) {
        put(
            "error",
            buildJsonObject {
                put("code", JsonPrimitive(code.wire))
                put("message", JsonPrimitive(code.message))
            },
        )
    }

    fun event(name: String, data: JsonObject): ByteArray? = buildJsonObject {
        put("v", JsonPrimitive(Protocol.VERSION))
        put("event", JsonPrimitive(name))
        put("data", data)
    }.toString().encodeToByteArray().takeIf { it.size <= Protocol.MAX_EVENT_BYTES }

    private fun envelope(id: String?, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): ByteArray =
        buildJsonObject {
            put("v", JsonPrimitive(Protocol.VERSION))
            put("id", if (id == null) JsonNull else JsonPrimitive(id))
            body()
        }.toString().encodeToByteArray()
}
