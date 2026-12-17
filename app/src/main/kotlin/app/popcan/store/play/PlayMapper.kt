package app.popcan.store.play

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.StoreException
import app.popcan.store.protocol.Text
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.model.DataSafetyEntryType
import com.aurora.gplayapi.model.DataSafetyReport
import com.aurora.gplayapi.model.Rating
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
            ratings = app.rating.count.takeIf { it > 0 } ?: stars(app.rating).sum(),
            downloads = Text.line(app.downloadString, StoreApp.MAX_DOWNLOADS).removeSuffix("+"),
            downloadCount = app.installs.coerceIn(0, Listing.MAX_COUNT),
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
            listing = listing(app),
            offerType = app.offerType,
        )
    }

    private fun listing(app: App): Listing {
        val safety = app.dataSafety
        return Listing(
            ads = app.containsAds,
            inAppPurchases = Text.line(app.inAppPurchases, Listing.MAX_LABEL),
            ageRating = AgeRating(
                title = Text.line(app.contentRating.title, Listing.MAX_LABEL),
                reason = Text.block(app.contentRating.recommendation, Listing.MAX_REASON),
                description = Text.block(app.contentRating.description, Listing.MAX_REASON),
            ),
            stars = stars(app.rating),
            developer = Developer(
                email = listOf(app.developerEmail, app.support.developerEmail).firstOrNull(Names::isEmail).orEmpty(),
                website = DownloadUrls.link(app.developerWebsite),
                address = Text.block(app.developerAddress.replace("<br/>", "\n"), Listing.MAX_REASON).trim(),
                phone = Text.line(app.support.developerPhoneNumber, Listing.MAX_PHONE),
            ),
            privacyPolicy = DownloadUrls.link(app.privacyPolicyUrl).ifEmpty { DownloadUrls.link(safety?.privacyUrl.orEmpty()) },
            permissions = app.permissions.asSequence()
                .filter(Names::isPermission)
                .distinct()
                .take(Listing.MAX_PERMISSIONS)
                .toList(),
            shared = section(safety, DataSafetyEntryType.DATA_SHARED),
            collected = section(safety, DataSafetyEntryType.DATA_COLLECTED),
            security = practices(safety),
            accountDeletion = DownloadUrls.link(safety?.accountDeletionUrl.orEmpty()),
            dataDeletion = DownloadUrls.link(safety?.dataDeletionUrl.orEmpty()),
        )
    }

    private fun stars(rating: Rating): List<Long> =
        listOf(rating.oneStar, rating.twoStar, rating.threeStar, rating.fourStar, rating.fiveStar)
            .map { it.coerceIn(0, Listing.MAX_COUNT) }

    private fun section(report: DataSafetyReport?, type: DataSafetyEntryType): DataSection? {
        val entry = report?.entries?.firstOrNull { it.type == type } ?: return null
        val title = Text.line(entry.name, Listing.MAX_LABEL)
        val items = entry.subEntries.asSequence()
            .flatMap { group ->
                val category = Text.line(group.name, Listing.MAX_LABEL)
                group.data.asSequence().map {
                    DataUse(
                        category = category,
                        name = Text.line(it.name, Listing.MAX_LABEL),
                        purpose = Text.line(it.reason, Listing.MAX_PURPOSE),
                        optional = it.optional,
                    )
                }
            }
            .filter { it.name.isNotBlank() }
            .take(Listing.MAX_DATA)
            .toList()
        if (title.isBlank() && items.isEmpty()) return null
        return DataSection(title, Text.block(entry.description, Listing.MAX_REASON), items)
    }

    private fun practices(report: DataSafetyReport?): List<Practice> =
        report?.entries?.firstOrNull { it.type == DataSafetyEntryType.SECURITY_PRACTICES }?.subEntries.orEmpty()
            .asSequence()
            .map { Practice(Text.line(it.name, Listing.MAX_LABEL), Text.block(it.description, Listing.MAX_REASON)) }
            .filter { it.title.isNotBlank() }
            .take(Listing.MAX_PRACTICES)
            .toList()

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
    } catch (e: StackOverflowError) {
        throw StoreException(ErrorCode.UPSTREAM, e)
    }

    inline fun <T> website(block: () -> T): T = try {
        block()
    } catch (e: PlayException) {
        throw if (e is PlayException.RateLimited) e else StoreException(ErrorCode.UPSTREAM, e)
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
