package app.popcan.store.play

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.ReviewSort
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.PlayClient
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.model.BundleCursor
import com.aurora.gplayapi.session.PlaySession
import com.aurora.gplayapi.session.PlaySessions
import com.aurora.gplayapi.web.WebClient
import com.aurora.gplayapi.web.WebPlayClient
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface Sessions : PlaySessions {
    suspend fun replace(rejected: PlaySession)
}

class PlayCatalog(
    private val engine: GuardEngine,
    private val sessions: Sessions,
    private val abis: List<String>,
    locale: () -> Locale,
) : Catalog {
    private val web = WebPlayClient(engine, locale)
    private val pages = WebClient(engine, locale)
    private val deliveries = Mutex()

    override suspend fun search(query: String, page: String?): SearchPage = PlayMapper.mapped {
        sessions.session()
        val bundle = PlayMapper.website {
            if (page == null) web.search.results(query) else web.search.next(query, BundleCursor("", page))
        }
        val found = bundle.clusters.asSequence()
            .flatMap { it.apps }
            .filter { Names.isPackage(it.packageName) }
            .distinctBy { it.packageName }
            .take(Protocol.MAX_SEARCH_APPS)
            .toList()
        val known = if (found.isEmpty()) {
            emptyMap()
        } else {
            load(found.map { it.packageName }).associateBy { it.packageName }
        }
        val apps = found.mapNotNull { known[it.packageName] ?: PlayMapper.app(it) }
        SearchPage(apps, bundle.next?.nextPageUrl?.takeIf { it != page && Names.isPageToken(it) })
    }

    override suspend fun details(packages: List<String>): List<StoreApp> = PlayMapper.mapped { load(packages) }

    override suspend fun reviews(packageName: String, sort: ReviewSort, page: String?): ReviewPage = PlayMapper.mapped {
        sessions.session()
        val answer = PlayMapper.website { pages.fetch(listOf(PlayReviews.request(packageName, sort, page))) }
        PlayReviews.page(answer[PlayReviews.TAG]?.get(packageName), page)
    }

    override suspend fun delivery(packageName: String, versionCode: Long, installedCertSha1: String?): DeliveryPlan =
        PlayMapper.mapped {
            deliveries.withLock {
                val app = load(listOf(packageName)).firstOrNull() ?: throw StoreException(ErrorCode.NOT_FOUND)
                if (app.offerType != 1) throw StoreException(ErrorCode.NOT_SUPPORTED)
                val delivery = if (app.free) {
                    engine.acquiringFree(packageName, versionCode) { resolve(packageName, versionCode, installedCertSha1) }
                } else {
                    resolve(packageName, versionCode, installedCertSha1)
                }
                if (delivery.encryption != null || delivery.forwardLocked) throw StoreException(ErrorCode.NOT_SUPPORTED)
                if (delivery.versionCode != 0L && delivery.versionCode != versionCode) {
                    throw StoreException(ErrorCode.NOT_FOUND)
                }
                DeliveryPlan.of(packageName, abis, delivery.files.map(PlayMapper::file))
            }
        }

    private suspend fun resolve(packageName: String, versionCode: Long, certSha1: String?) = retried { client ->
        client.delivery.resolveDelivery(
            packageName = packageName,
            versionCode = versionCode,
            offerType = 1,
            certificateHash = certSha1?.let(PlayMapper::certificateParameter),
            patchFormats = emptyList(),
        )
    }

    private suspend fun load(packages: List<String>): List<StoreApp> {
        val wanted = packages.toSet()
        return retried { client -> client.apps.details(packages) }
            .asSequence()
            .mapNotNull(PlayMapper::app)
            .filter { it.packageName in wanted }
            .distinctBy { it.packageName }
            .toList()
    }

    private suspend fun <T> retried(block: suspend (PlayClient) -> T): T {
        val session = sessions.session()
        return try {
            block(PlayClient(engine, { session }))
        } catch (_: PlayException.Unauthorized) {
            sessions.replace(session)
            val renewed = sessions.session()
            block(PlayClient(engine, { renewed }))
        }
    }
}
