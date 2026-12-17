package app.popcan.store.play

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.StoreException
import app.popcan.store.protocol.Text
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.model.Restriction
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException

object PlayMapper {
    fun app(app: App): StoreApp? {
        if (!Names.isPackage(app.packageName)) return null
        return StoreApp(
            packageName = app.packageName,
            name = Text.line(app.displayName, StoreApp.MAX_NAME),
            developer = Text.line(app.developerName, StoreApp.MAX_NAME),
            icon = app.iconArtwork.url.takeIf(DownloadUrls::isImage).orEmpty(),
            rating = app.rating.average.takeIf { it in 0f..5f } ?: 0f,
            ratings = app.rating.count.coerceAtLeast(0),
            free = app.isFree,
            price = Text.line(app.price, 64),
            available = app.restriction == Restriction.AVAILABLE,
            restriction = if (app.restriction == Restriction.AVAILABLE) "" else app.restriction.name.lowercase(),
            versionCode = app.versionCode.coerceAtLeast(0),
            versionName = Text.line(app.versionName, StoreApp.MAX_NAME),
            size = app.size.coerceAtLeast(0),
            updated = Text.line(app.updatedOn, 64),
            category = Text.line(app.categoryName, StoreApp.MAX_NAME),
            summary = Text.line(app.shortDescription.ifBlank { app.summary }.ifBlank { app.tagline }, StoreApp.MAX_SUMMARY),
            certSha256 = certificates(app),
            libraries = app.dependencies.dependentLibraries.asSequence()
                .filter { Names.isPackage(it.packageName) && it.versionCode > 0 }
                .map { Library(it.packageName, it.versionCode) }
                .take(StoreApp.MAX_LIBRARIES)
                .toList(),
            description = Text.block(app.description, StoreApp.MAX_DESCRIPTION),
            changes = Text.block(app.changes, StoreApp.MAX_CHANGES),
            screenshots = app.screenshots.asSequence()
                .map { it.url }
                .filter(DownloadUrls::isImage)
                .take(StoreApp.MAX_SCREENSHOTS)
                .toList(),
            offerType = app.offerType,
        )
    }

    fun file(file: AppFile): OfferedFile = OfferedFile(
        name = file.name,
        kind = when (file.type) {
            AppFile.Type.BASE -> FileKind.BASE
            AppFile.Type.SPLIT -> FileKind.SPLIT
            AppFile.Type.OBB, AppFile.Type.PATCH -> FileKind.OBB
        },
        url = file.url,
        size = file.size,
        sha256 = file.sha256,
        sha1 = file.sha1,
    )

    inline fun <T> mapped(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw failure(e)
    }

    fun failure(e: Throwable): StoreException = when (e) {
        is StoreException -> e
        is PlayException.Unauthorized -> StoreException(ErrorCode.SIGN_IN_REQUIRED)
        is PlayException.RequiresAccount -> StoreException(ErrorCode.SIGN_IN_REQUIRED)
        is PlayException.AppNotPurchased -> StoreException(ErrorCode.NOT_OWNED)
        is PlayException.AppNotSupported -> StoreException(ErrorCode.NOT_SUPPORTED)
        is PlayException.NotFound, is PlayException.AppRemoved, is PlayException.NoFilesAvailable ->
            StoreException(ErrorCode.NOT_FOUND)
        is PlayException.RateLimited -> StoreException(ErrorCode.RATE_LIMITED)
        is PlayException -> StoreException(ErrorCode.UPSTREAM)
        is BodyTooLarge -> StoreException(ErrorCode.TOO_LARGE)
        is BlockedRequest -> StoreException(ErrorCode.UPSTREAM)
        is IOException -> StoreException(ErrorCode.NETWORK)
        else -> StoreException(ErrorCode.UPSTREAM)
    }

    fun certificateParameter(sha1Hex: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            ByteArray(sha1Hex.length / 2) { sha1Hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() },
        )

    private fun certificates(app: App): List<String> = app.certificateSetList.asSequence()
        .mapNotNull { digest(it.sha256) }
        .distinct()
        .take(StoreApp.MAX_CERTIFICATES)
        .toList()

    private fun digest(encoded: String): String? {
        if (encoded.length > 64) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return if (bytes.size == 32) bytes.joinToString("") { "%02x".format(it) } else null
    }
}
