package app.popcan.store.play

import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.ReviewSort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

data class Library(val packageName: String, val versionCode: Long)

data class StoreApp(
    val packageName: String,
    val name: String = "",
    val developer: String = "",
    val icon: String = "",
    val rating: Float = 0f,
    val ratings: Long = 0,
    val downloads: String = "",
    val downloadCount: Long = 0,
    val free: Boolean = false,
    val price: String = "",
    val available: Boolean = false,
    val restriction: String = "",
    val versionCode: Long = 0,
    val versionName: String = "",
    val size: Long = 0,
    val updated: String = "",
    val category: String = "",
    val summary: String = "",
    val certSha256: List<String> = emptyList(),
    val libraries: List<Library> = emptyList(),
    val description: String = "",
    val changes: String = "",
    val screenshots: List<String> = emptyList(),
    val listing: Listing = Listing(),
    val offerType: Int = 1,
) {
    fun card(): JsonObject = buildJsonObject { head() }

    fun details(full: Boolean): JsonObject = buildJsonObject {
        head()
        put("certSha256", JsonArray(certSha256.map(::JsonPrimitive)))
        put(
            "libraries",
            JsonArray(
                libraries.map {
                    buildJsonObject {
                        put("package", JsonPrimitive(it.packageName))
                        put("versionCode", JsonPrimitive(it.versionCode))
                    }
                },
            ),
        )
        if (full) {
            put("description", JsonPrimitive(description))
            put("changes", JsonPrimitive(changes))
            put("screenshots", JsonArray(screenshots.map(::JsonPrimitive)))
            listing.json().forEach(::put)
        }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.head() {
        put("package", JsonPrimitive(packageName))
        put("name", JsonPrimitive(name))
        put("developer", JsonPrimitive(developer))
        put("icon", JsonPrimitive(icon))
        put("rating", JsonPrimitive(rating))
        put("ratings", JsonPrimitive(ratings))
        if (downloads.isNotEmpty()) put("downloads", JsonPrimitive(downloads))
        if (downloadCount > 0) put("downloadCount", JsonPrimitive(downloadCount))
        put("free", JsonPrimitive(free))
        put("price", JsonPrimitive(price))
        put("available", JsonPrimitive(available))
        put("restriction", JsonPrimitive(restriction))
        put("versionCode", JsonPrimitive(versionCode))
        put("versionName", JsonPrimitive(versionName))
        put("size", JsonPrimitive(size))
        put("updated", JsonPrimitive(updated))
        put("category", JsonPrimitive(category))
        put("summary", JsonPrimitive(summary))
    }

    companion object {
        const val MAX_NAME = 120
        const val MAX_URL = 1024
        const val MAX_SUMMARY = 200
        const val MAX_DESCRIPTION = 8000
        const val MAX_CHANGES = 2000
        const val MAX_SCREENSHOTS = 16
        const val MAX_CERTIFICATES = 16
        const val MAX_LIBRARIES = 16
        const val MAX_DOWNLOADS = 32
    }
}

data class SearchPage(val apps: List<StoreApp>, val next: String?) {
    init {
        require(apps.size <= Protocol.MAX_SEARCH_APPS)
    }
}

interface Catalog {
    suspend fun search(query: String, page: String?): SearchPage

    suspend fun details(packages: List<String>): List<StoreApp>

    suspend fun reviews(packageName: String, sort: ReviewSort, page: String?): ReviewPage

    suspend fun delivery(packageName: String, versionCode: Long, installedCertSha1: String?): DeliveryPlan
}
