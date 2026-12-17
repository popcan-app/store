package app.popcan.store.play

import app.popcan.store.Fuzz
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.net.HttpMethod
import com.aurora.gplayapi.net.HttpResponse
import com.aurora.gplayapi.net.PlayRequest
import com.aurora.gplayapi.session.AuthenticatedSession
import com.aurora.gplayapi.session.PlaySession
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayCatalogTest {
    private class FixedSessions(var session: PlaySession, val renewed: PlaySession = session) : Sessions {
        var replaced = 0

        override suspend fun session() = session

        override suspend fun replace(rejected: PlaySession) {
            replaced++
            session = renewed
        }
    }

    private val sha = ByteArray(32) { 7 }

    private fun catalog(session: PlaySession, engine: FakeEngine, sessions: FixedSessions = FixedSessions(session)) =
        PlayCatalog(GuardEngine(engine) { true }, sessions, listOf("arm64-v8a")) { PlayFixtures.locale }

    private fun code(block: suspend () -> Unit): ErrorCode =
        assertThrows(StoreException::class.java) { runBlocking { block() } }.code

    @Test
    fun searchMergesWebResultsWithTheDeviceView() = runBlocking {
        val engine = FakeEngine { request ->
            when {
                request.url.endsWith("getItems") -> PlayFixtures.ok(PlayFixtures.items(PlayFixtures.item("com.example.two"), PlayFixtures.item("com.example.one")))
                else -> PlayFixtures.ok(PlayFixtures.resource("search.txt"))
            }
        }
        val page = catalog(PlayFixtures.anonymous(), engine).search("notes", null)
        assertEquals(listOf("com.example.one", "com.example.two", "com.example.web"), page.apps.map { it.packageName })
        assertEquals("Example app", page.apps[0].name)
        assertEquals(12, page.apps[0].versionCode)
        assertTrue(page.apps[0].free)
        assertFalse(page.apps[2].available && page.apps[2].free)
        assertEquals("NEXT_page-1==", page.next)
    }

    @Test
    fun searchNeverCarriesTheAccount() = runBlocking {
        val engine = FakeEngine { request ->
            if (request.url.endsWith("getItems")) {
                PlayFixtures.ok(PlayFixtures.items(PlayFixtures.item("com.example.one", signedIn = true)))
            } else {
                PlayFixtures.ok(PlayFixtures.resource("search.txt"))
            }
        }
        catalog(PlayFixtures.account(), engine).search("notes", "abc")
        val web = engine.requests.filter { it.url.startsWith("https://play.google.com/") }
        assertTrue(web.isNotEmpty())
        for (request in web) {
            assertFalse(request.headers.keys.any { it.equals("authorization", true) || it.equals("cookie", true) || it.startsWith("X-DFE", true) })
            val body = (request.body as com.aurora.gplayapi.net.RequestBody.Bytes).bytes.decodeToString()
            assertFalse("owner" in body || "auth-1" in body)
        }
    }

    @Test
    fun hostilePageTokensAreDropped() = runBlocking {
        val engine = FakeEngine { request ->
            PlayFixtures.ok(if (request.url.endsWith("getItems")) PlayFixtures.items() else PlayFixtures.resource("search-hostile-token.txt"))
        }
        assertNull(catalog(PlayFixtures.anonymous(), engine).search("notes", null).next)
    }

    @Test
    fun detailsCarryVersionsAndCertificates() = runBlocking {
        val engine = FakeEngine {
            PlayFixtures.ok(PlayFixtures.items(PlayFixtures.item("com.example.one"), PlayFixtures.item("com.example.unasked")))
        }
        val apps = catalog(PlayFixtures.anonymous(), engine).details(listOf("com.example.one", "com.example.gone"))
        assertEquals(listOf("com.example.one"), apps.map { it.packageName })
        assertEquals(12, apps[0].versionCode)
        assertEquals(listOf("02".repeat(32)), apps[0].certSha256)
        assertEquals(1, engine.requests.size)
    }

    @Test
    fun anonymousDeliverySendsNeitherAcquireNorPurchase() = runBlocking {
        val engine = FakeEngine { request ->
            PlayFixtures.ok(if (request.url.endsWith("getItems")) PlayFixtures.items(PlayFixtures.item("com.example.one")) else PlayFixtures.delivery(sha, 9))
        }
        val plan = catalog(PlayFixtures.anonymous(), engine).delivery("com.example.one", 12, "ab".repeat(20))
        assertEquals(listOf("base.apk", "config.arm64_v8a.apk"), plan.files.map { it.name })
        assertEquals(listOf("play.googleapis.com/fdfe/getItems", "play.googleapis.com/fdfe/delivery"), engine.paths)
        assertEquals("q6urq6urq6urq6urq6urq6urq6s", engine.requests[1].query["ch"])
    }

    private fun accountEngine(micros: Long, status: Int = 1) = FakeEngine { request ->
        PlayFixtures.ok(
            when (request.url.substringAfterLast('/')) {
                "getItems" -> PlayFixtures.items(PlayFixtures.item("com.example.one", micros, signedIn = true))
                "delivery" -> PlayFixtures.accountDelivery(sha, 9, status)
                else -> ByteArray(0)
            },
        )
    }

    @Test
    fun freeAppIsAcquiredForTheAccount() = runBlocking {
        val engine = accountEngine(0)
        catalog(PlayFixtures.account(), engine).delivery("com.example.one", 12, null)
        assertEquals(listOf("getItems", "acquire", "purchase", "delivery"), engine.paths.map { it.substringAfterLast('/') })
        assertEquals("1", engine.requests[2].query["ot"])
    }

    @Test
    fun paidAppIsNeverAcquiredOrPurchased() = runBlocking {
        val owned = accountEngine(990_000)
        catalog(PlayFixtures.account(), owned).delivery("com.example.one", 12, null)
        assertEquals(listOf("getItems", "delivery"), owned.paths.map { it.substringAfterLast('/') })

        val unowned = accountEngine(990_000, status = 3)
        assertEquals(ErrorCode.NOT_OWNED, code { catalog(PlayFixtures.account(), unowned).delivery("com.example.one", 12, null) })
        assertTrue(unowned.paths.none { "acquire" in it || "purchase" in it })
    }

    @Test
    fun refusesEncryptedAndOtherVersions() {
        fun engine(body: ByteArray) = FakeEngine { request ->
            PlayFixtures.ok(if (request.url.endsWith("getItems")) PlayFixtures.items(PlayFixtures.item("com.example.one")) else body)
        }
        assertEquals(ErrorCode.NOT_SUPPORTED, code { catalog(PlayFixtures.anonymous(), engine(PlayFixtures.delivery(sha, 9, encrypted = true))).delivery("com.example.one", 12, null) })
        assertEquals(ErrorCode.NOT_FOUND, code { catalog(PlayFixtures.anonymous(), engine(PlayFixtures.delivery(sha, 9, served = 13))).delivery("com.example.one", 12, null) })
        assertEquals(ErrorCode.NOT_FOUND, code { catalog(PlayFixtures.anonymous(), FakeEngine { PlayFixtures.ok(ByteArray(0)) }).delivery("com.example.one", 12, null) })
    }

    @Test
    fun rejectedSessionIsRenewedOnce() = runBlocking {
        val engine = FakeEngine { request ->
            if (request.headers["Authorization"] == "Bearer auth-2") {
                PlayFixtures.ok(PlayFixtures.items(PlayFixtures.item("com.example.one", signedIn = true)))
            } else {
                HttpResponse(401, ByteArray(0))
            }
        }
        val sessions = FixedSessions(PlayFixtures.account(), PlayFixtures.account(auth = "auth-2"))
        assertEquals(1, catalog(sessions.session, engine, sessions).details(listOf("com.example.one")).size)
        assertEquals(1, sessions.replaced)

        val dead = FixedSessions(PlayFixtures.account())
        val refusing = FakeEngine { HttpResponse(401, "secret reason".encodeToByteArray()) }
        assertEquals(ErrorCode.SIGN_IN_REQUIRED, code { catalog(dead.session, refusing, dead).details(listOf("com.example.one")) })
        assertEquals(1, dead.replaced)
    }

    @Test
    fun failuresCarryNoUpstreamText() {
        val cases = mapOf(429 to ErrorCode.RATE_LIMITED, 500 to ErrorCode.UPSTREAM, 404 to ErrorCode.NOT_FOUND, 418 to ErrorCode.UPSTREAM)
        for ((status, expected) in cases) {
            val engine = FakeEngine { HttpResponse(status, "owner@example.com".encodeToByteArray()) }
            val e = assertThrows(StoreException::class.java) {
                runBlocking { catalog(PlayFixtures.anonymous(), engine).details(listOf("com.example.one")) }
            }
            assertEquals(expected, e.code)
            assertFalse("owner" in e.stackTraceToString())
        }
        val offline = FakeEngine { throw IOException("owner@example.com") }
        assertEquals(ErrorCode.NETWORK, code { catalog(PlayFixtures.anonymous(), offline).details(listOf("com.example.one")) })
    }

    @Test
    fun guardBlocksEverythingElse() = runBlocking {
        val engine = FakeEngine { PlayFixtures.ok(ByteArray(0)) }
        val guard = GuardEngine(engine) { true }
        val blocked = listOf(
            PlayRequest(HttpMethod.GET, "https://example.com/token"),
            PlayRequest(HttpMethod.GET, "http://play.googleapis.com/fdfe/delivery"),
            PlayRequest(HttpMethod.GET, "https://android.clients.google.com/fdfe/api/userProfile"),
            PlayRequest(HttpMethod.POST, "https://android.clients.google.com/fdfe/acceptTos"),
            PlayRequest(HttpMethod.POST, "https://android.clients.google.com/fdfe/acquire"),
            PlayRequest(HttpMethod.GET, "https://android.clients.google.com/fdfe/purchase"),
            PlayRequest(HttpMethod.POST, "https://android.clients.google.com/fdfe/../fdfe/purchase"),
        )
        for (request in blocked) assertThrows(BlockedRequest::class.java) { runBlocking { guard.execute(request) } }
        val purchase = PlayRequest(
            HttpMethod.POST,
            "https://android.clients.google.com/fdfe/purchase",
            mapOf("doc" to "com.example.two", "vc" to "12", "ot" to "1"),
        )
        assertEquals(400, guard.execute(purchase).code)
        guard.acquiringFree("com.example.one", 12) { assertEquals(400, guard.execute(purchase).code) }
        guard.acquiringFree("com.example.two", 12) { assertEquals(400, guard.execute(purchase.copy(query = purchase.query + ("ot" to "2"))).code) }
        assertTrue(engine.requests.isEmpty())
        guard.acquiringFree("com.example.two", 12) { assertEquals(200, guard.execute(purchase).code) }
        assertEquals(400, guard.execute(purchase).code)
    }

    @Test
    fun nothingIsSentWhileClosed() {
        val engine = FakeEngine { PlayFixtures.ok(ByteArray(0)) }
        val guard = GuardEngine(engine) { false }
        assertThrows(BlockedRequest::class.java) {
            runBlocking { guard.execute(PlayRequest(HttpMethod.POST, "https://play.googleapis.com/checkin")) }
        }
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun fuzzAnswers() {
        val session = PlayFixtures.anonymous()
        val account: AuthenticatedSession = PlayFixtures.account()
        val search = PlayFixtures.resource("search.txt")
        val items = PlayFixtures.items(PlayFixtures.item("com.example.one", signedIn = true))
        fun tolerated(block: suspend () -> Unit) = try {
            runBlocking { block() }
        } catch (_: StoreException) {
            Unit
        }
        Fuzz.bytes("search", listOf(search)) { input ->
            tolerated {
                val page = catalog(session, FakeEngine { PlayFixtures.ok(if (it.url.endsWith("getItems")) items else input) }).search("notes", null)
                assertTrue(page.apps.size <= 50)
            }
        }
        Fuzz.bytes("items", listOf(items)) { input ->
            tolerated {
                for (app in catalog(account, FakeEngine { PlayFixtures.ok(input) }).details(listOf("com.example.one"))) {
                    assertTrue(app.name.length <= StoreApp.MAX_NAME && app.name.none { it.isISOControl() })
                    assertTrue(app.certSha256.all { it.length == 64 })
                }
            }
        }
        Fuzz.bytes("delivery", listOf(PlayFixtures.delivery(sha, 9))) { input ->
            tolerated {
                val plan = catalog(session, FakeEngine { PlayFixtures.ok(if (it.url.endsWith("getItems")) items else input) }).delivery("com.example.one", 12, null)
                assertTrue(plan.files.all { DownloadUrls.isAllowed(it.url) && it.size > 0 })
            }
        }
    }
}
