package app.popcan.store

import app.popcan.store.auth.Auth
import app.popcan.store.auth.PlaySessionMaker
import app.popcan.store.auth.SignInFlow
import app.popcan.store.download.Cancellation
import app.popcan.store.download.Fetcher
import app.popcan.store.play.GuardEngine
import app.popcan.store.play.Http
import app.popcan.store.play.PlayCatalog
import app.popcan.store.play.ReviewPage
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Mode
import app.popcan.store.protocol.ReviewSort
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.engine.OkHttpEngine
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder

@Category(Network::class)
class LiveTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun anonymousSearchDetailsAndDownload() = runBlocking {
        val client = Http.client()
        val device = checkNotNull(DeviceRegistry.byId("px_9a"))
        lateinit var auth: Auth<String>
        val engine = GuardEngine(OkHttpEngine(Http.api(client))) { auth.mayUseNetwork() }
        val maker = PlaySessionMaker(engine, { device }, { Locale.US }, System::currentTimeMillis)
        auth = Auth(MemoryVault(), NoAccounts, maker, SignInFlow({ 0 })) {}
        val catalog = PlayCatalog(engine, auth, listOf("arm64-v8a")) { Locale.US }

        assertEquals(
            ErrorCode.MODE_REQUIRED,
            assertThrows(StoreException::class.java) { runBlocking { catalog.search("calculator", null) } }.code,
        )
        auth.select(Mode.ANONYMOUS, null, false)
        val page = catalog.search("calculator", null)
        println("search: ${page.apps.size} apps, ${page.apps.count { it.versionCode > 0 }} with a version, next ${page.next != null}")
        val app = catalog.details(listOf(APP, "com.example.missing")).single()
        println("details: ${app.packageName} ${app.versionCode}, ${app.certSha256.size} certificates")
        assertTrue(app.free && app.versionCode > 0)
        println("listing: ${app.downloads}, ${app.details(full = true).keys}")
        for (sort in ReviewSort.entries) {
            val first = catalog.reviews(APP, sort, null)
            val second = catalog.reviews(APP, sort, checkNotNull(first.next))
            println("reviews: ${sort.wire}, ${first.reviews.size} and ${second.reviews.size}")
            assertTrue(first.reviews.isNotEmpty() && second.reviews.isNotEmpty() && first.reviews != second.reviews)
        }
        assertEquals(ReviewPage(emptyList(), null), catalog.reviews("com.example.missing", ReviewSort.HELPFUL, null))
        val plan = catalog.delivery(APP, app.versionCode, null)
        println("delivery: " + plan.files.joinToString { "${it.name} ${it.size} ${it.hash.algorithm}" })
        val file = plan.files.minBy { it.size }
        val target = folder.root.resolve("part")
        Fetcher(client) { Thread.sleep(1000L shl it) }.fetch(file, target, Cancellation()) {}
        assertEquals(file.size, target.length())
        println("download: ${file.name} verified")
    }

    private companion object {
        const val APP = "com.google.android.calculator"
    }
}
