package app.popcan.store.play

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.ReviewSort
import app.popcan.store.protocol.StoreException
import app.popcan.store.protocol.Text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull

data class Review(
    val author: String,
    val stars: Int,
    val time: Long,
    val text: String,
    val version: String,
    val helpful: Long,
    val reply: String,
    val replyTime: Long,
) {
    fun json(): JsonObject = buildJsonObject {
        if (author.isNotEmpty()) put("author", JsonPrimitive(author))
        put("stars", JsonPrimitive(stars))
        if (time > 0) put("time", JsonPrimitive(time))
        if (text.isNotEmpty()) put("text", JsonPrimitive(text))
        if (version.isNotEmpty()) put("version", JsonPrimitive(version))
        if (helpful > 0) put("helpful", JsonPrimitive(helpful))
        if (reply.isNotEmpty()) {
            put(
                "reply",
                buildJsonObject {
                    put("text", JsonPrimitive(reply))
                    if (replyTime > 0) put("time", JsonPrimitive(replyTime))
                },
            )
        }
    }
}

data class ReviewPage(val reviews: List<Review>, val next: String?)

object PlayReviews {
    const val TAG = "Reviews"
    const val MAX_TEXT = 2000
    private const val RPC = "oCPfdb"
    private const val MAX_SECONDS = 253_402_300_799L

    fun request(packageName: String, sort: ReviewSort, page: String?): String {
        val order = when (sort) {
            ReviewSort.HELPFUL -> 1
            ReviewSort.NEWEST -> 2
        }
        val argument = buildJsonArray {
            add(JsonNull)
            add(
                buildJsonArray {
                    add(JsonPrimitive(2))
                    add(JsonPrimitive(order))
                    add(JsonArray(listOf(JsonPrimitive(Protocol.MAX_REVIEWS), JsonNull, JsonPrimitive(page))))
                    add(JsonNull)
                    add(JsonArray(List(9) { JsonNull }))
                },
            )
            add(JsonArray(listOf(JsonPrimitive(packageName), JsonPrimitive(7))))
        }
        return JsonArray(
            listOf(JsonPrimitive(RPC), JsonPrimitive(argument.toString()), JsonNull, JsonPrimitive("$TAG@$packageName")),
        ).toString()
    }

    fun page(answer: JsonElement?, asked: String?): ReviewPage {
        if (answer !is JsonArray || answer.isEmpty()) throw StoreException(ErrorCode.UPSTREAM)
        val reviews = (answer.at(0) as? JsonArray).orEmpty().asSequence()
            .mapNotNull(::review)
            .take(Protocol.MAX_REVIEWS)
            .toList()
        val next = answer.at(1, 1).text().takeIf { reviews.isNotEmpty() && it != asked && Names.isPageToken(it) }
        return ReviewPage(reviews, next)
    }

    private fun review(entry: JsonElement): Review? {
        val stars = entry.at(2).number().takeIf { it in 1..5 } ?: return null
        return Review(
            author = Text.line(entry.at(1, 0).text(), StoreApp.MAX_NAME),
            stars = stars.toInt(),
            time = entry.at(5, 0).millis(),
            text = Text.block(entry.at(4).text(), MAX_TEXT),
            version = Text.line(entry.at(10).text(), StoreApp.MAX_NAME),
            helpful = entry.at(6).number().coerceAtLeast(0),
            reply = Text.block(entry.at(7, 1).text(), MAX_TEXT),
            replyTime = entry.at(7, 2, 0).millis(),
        )
    }

    private fun JsonElement?.at(vararg path: Int): JsonElement? = path.fold(this) { node, index ->
        val items = node as? JsonArray
        val sparse = items?.lastOrNull() as? JsonObject
        if (sparse == null || index < items.size - 1) items?.getOrNull(index) else sparse[(index + 1).toString()]
    }

    private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun JsonElement?.number(): Long = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: 0

    private fun JsonElement?.millis(): Long = number().takeIf { it in 1..MAX_SECONDS }?.times(1000) ?: 0
}
