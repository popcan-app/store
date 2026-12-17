package app.popcan.store.play

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

data class AgeRating(val title: String = "", val reason: String = "", val description: String = "")

data class Developer(val email: String = "", val website: String = "", val address: String = "", val phone: String = "")

data class DataUse(val category: String, val name: String, val purpose: String, val optional: Boolean)

data class DataSection(val title: String, val description: String, val items: List<DataUse>)

data class Practice(val title: String, val description: String)

data class Listing(
    val ads: Boolean = false,
    val inAppPurchases: String = "",
    val ageRating: AgeRating = AgeRating(),
    val stars: List<Long> = emptyList(),
    val developer: Developer = Developer(),
    val privacyPolicy: String = "",
    val permissions: List<String> = emptyList(),
    val shared: DataSection? = null,
    val collected: DataSection? = null,
    val security: List<Practice> = emptyList(),
    val accountDeletion: String = "",
    val dataDeletion: String = "",
) {
    fun json(): JsonObject = buildJsonObject {
        put("ads", JsonPrimitive(ads))
        text("inAppPurchases", inAppPurchases)
        if (ageRating.title.isNotEmpty()) {
            part("ageRating") {
                text("title", ageRating.title)
                text("reason", ageRating.reason)
                text("description", ageRating.description)
            }
        }
        if (stars.any { it > 0 }) put("stars", JsonArray(stars.map(::JsonPrimitive)))
        part("contact") {
            text("email", developer.email)
            text("website", developer.website)
            text("address", developer.address)
            text("phone", developer.phone)
        }
        text("privacyPolicy", privacyPolicy)
        if (permissions.isNotEmpty()) put("permissions", JsonArray(permissions.map(::JsonPrimitive)))
        part("dataSafety") {
            shared?.let { put("shared", section(it)) }
            collected?.let { put("collected", section(it)) }
            if (security.isNotEmpty()) {
                put(
                    "security",
                    JsonArray(
                        security.map {
                            buildJsonObject {
                                text("title", it.title)
                                text("description", it.description)
                            }
                        },
                    ),
                )
            }
            text("accountDeletion", accountDeletion)
            text("dataDeletion", dataDeletion)
        }
    }

    private fun section(section: DataSection): JsonObject = buildJsonObject {
        text("title", section.title)
        text("description", section.description)
        put(
            "items",
            JsonArray(
                section.items.map {
                    buildJsonObject {
                        text("category", it.category)
                        text("name", it.name)
                        text("purpose", it.purpose)
                        put("optional", JsonPrimitive(it.optional))
                    }
                },
            ),
        )
    }

    private fun JsonObjectBuilder.text(key: String, value: String) {
        if (value.isNotEmpty()) put(key, JsonPrimitive(value))
    }

    private fun JsonObjectBuilder.part(key: String, build: JsonObjectBuilder.() -> Unit) {
        val content = buildJsonObject(build)
        if (content.isNotEmpty()) put(key, content)
    }

    companion object {
        const val MAX_LABEL = 120
        const val MAX_REASON = 500
        const val MAX_PURPOSE = 300
        const val MAX_PHONE = 40
        const val MAX_PERMISSIONS = 200
        const val MAX_DATA = 64
        const val MAX_PRACTICES = 16
        const val MAX_COUNT = 100_000_000_000L
    }
}
