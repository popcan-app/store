package app.popcan.store

import app.popcan.store.auth.Auth
import app.popcan.store.auth.PlaySessionMaker
import app.popcan.store.auth.SignInFlow
import app.popcan.store.download.Downloads
import app.popcan.store.download.Fetcher
import app.popcan.store.download.Staging
import app.popcan.store.play.Catalog
import app.popcan.store.play.DeliveryPlan
import app.popcan.store.play.FakeEngine
import app.popcan.store.play.Review
import app.popcan.store.play.ReviewPage
import app.popcan.store.play.SearchPage
import app.popcan.store.play.StoreApp
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.ReviewSort
import app.popcan.store.protocol.StoreException
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DispatcherTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val engine = FakeEngine { error("no request expected") }
    private val flow = SignInFlow({ 0 })
    private val auth = Auth(
        MemoryVault(),
        NoAccounts,
        PlaySessionMaker(engine, { error("no device") }, { Locale.US }, { 0 }),
        flow,
    ) {}
    private var lookup: suspend (List<String>) -> List<StoreApp> = { names -> names.map { StoreApp(it) } }
    private val catalog = object : Catalog {
        override suspend fun search(query: String, page: String?) = SearchPage(lookup(listOf("com.example.one")), "next")

        override suspend fun details(packages: List<String>) = lookup(packages)

        override suspend fun reviews(packageName: String, sort: ReviewSort, page: String?): ReviewPage {
            lookup(listOf(packageName))
            val review = Review("Example reader", 4, 1_700_000_000_000, "Useful", "", 0, "Thank you", 0)
            return ReviewPage(listOf(review), if (page == null) "${sort.wire}-2" else null)
        }

        override suspend fun delivery(packageName: String, versionCode: Long, installedCertSha1: String?): DeliveryPlan =
            throw StoreException(ErrorCode.NOT_OWNED)
    }
    private val downloads by lazy {
        Downloads(CoroutineScope(Dispatchers.Unconfined), Staging(folder.root.resolve("staging")), Fetcher(OkHttpClient()) {}, { 0 })
    }
    private val dispatcher by lazy { Dispatcher(auth, catalog, downloads, 7, "0.0.7") { "screen $it" } }

    private suspend fun send(method: String, params: String = "{}") =
        dispatcher.handle("""{"v":1,"id":"a","method":"$method","params":$params}""".encodeToByteArray()) {}

    private fun Reply<String>.json(): JsonObject = Json.parseToJsonElement(body.decodeToString()).jsonObject

    private fun Reply<String>.result(): JsonObject = json().getValue("result").jsonObject

    private fun Reply<String>.error(): String =
        json().getValue("error").jsonObject.getValue("code").jsonPrimitive.content

    @Test
    fun aDownloadNeedsAModeAndReportsWhyItFailed() = runBlocking {
        val params = """{"package":"com.example.one","versionCode":3}"""
        assertEquals("mode_required", send("download", params).error())
        assertNull(send("auth.select", """{"mode":"anonymous"}""").screen)
        val id = send("download", params).result().getValue("download").jsonPrimitive.content
        val status = send("download.status", """{"download":"$id"}""").result()
        assertEquals("failed", status.getValue("state").jsonPrimitive.content)
        assertEquals("not_owned", status.getValue("error").jsonPrimitive.content)
        assertEquals("unknown_download", send("download.open", """{"download":"$id","file":0}""").error())
        assertEquals(JsonObject(emptyMap()), send("download.release", """{"download":"$id"}""").result())
        assertEquals("unknown_download", send("download.status", """{"download":"$id"}""").error())
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun theSignInScreenComesBesideTheAnswerAndItsTicketIsNotInIt() = runBlocking {
        val reply = send("auth.select", """{"mode":"manual"}""")
        val ticket = checkNotNull(reply.screen).removePrefix("screen ")
        assertTrue(flow.isOpen(ticket))
        assertFalse(ticket in reply.body.decodeToString())
        assertEquals("sign_in", reply.result().getValue("action").jsonPrimitive.content)
        val status = reply.result().getValue("status").jsonObject
        assertEquals("none", status.getValue("mode").jsonPrimitive.content)
        assertEquals("open", status.getValue("signIn").jsonObject.getValue("state").jsonPrimitive.content)
    }

    @Test
    fun detailsKeepTheOrderAndNameWhatIsMissing() = runBlocking {
        lookup = { names -> names.filter { it != "com.example.two" }.reversed().map { StoreApp(it, description = "long") } }
        val result = send("details", """{"packages":["com.example.one","com.example.two","com.example.three"]}""").result()
        val apps = result.getValue("apps").jsonArray.map { it.jsonObject }
        assertEquals(listOf("com.example.one", "com.example.three"), apps.map { it.getValue("package").jsonPrimitive.content })
        assertTrue(apps.none { "description" in it })
        assertEquals(listOf("com.example.two"), result.getValue("missing").jsonArray.map { it.jsonPrimitive.content })
        val single = send("details", """{"packages":["com.example.one"]}""").result()
        assertEquals("long", single.getValue("apps").jsonArray[0].jsonObject.getValue("description").jsonPrimitive.content)
    }

    @Test
    fun reviewsComeInPagesAndLeaveOutWhatIsMissing() = runBlocking {
        val first = send("reviews", """{"package":"com.example.one","sort":"newest"}""").result()
        assertEquals("newest-2", first.getValue("next").jsonPrimitive.content)
        val expected = """[{"author":"Example reader","stars":4,"time":1700000000000,"text":"Useful","reply":{"text":"Thank you"}}]"""
        assertEquals(expected, first.getValue("reviews").toString())
        val last = send("reviews", """{"package":"com.example.one","page":"helpful-2"}""").result()
        assertEquals(JsonNull, last.getValue("next"))
        assertEquals("invalid_request", send("reviews", """{"package":"com.example.one","sort":"best"}""").error())
    }

    @Test
    fun lookupsAreLimitedAndTheSlotsComeBack(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        lookup = { gate.await(); emptyList() }
        val running = List(Protocol.MAX_CALLS) {
            async(start = CoroutineStart.UNDISPATCHED) { send("search", """{"query":"notes"}""") }
        }
        assertEquals("busy", send("search", """{"query":"notes"}""").error())
        assertEquals("none", send("auth.select", """{"mode":"none"}""").result().getValue("status").jsonObject.getValue("mode").jsonPrimitive.content)
        gate.complete(Unit)
        running.forEach { assertEquals("next", it.await().result().getValue("next").jsonPrimitive.content) }
        assertEquals("next", send("search", """{"query":"notes"}""").result().getValue("next").jsonPrimitive.content)
    }

    @Test
    fun unexpectedFailuresSayNothing() = runBlocking {
        lookup = { error("secret detail") }
        val reply = send("details", """{"packages":["com.example.one"]}""")
        assertEquals("internal", reply.error())
        assertFalse("secret" in reply.body.decodeToString())
        lookup = { throw IOException("secret detail") }
        assertEquals("internal", send("details", """{"packages":["com.example.one"]}""").error())
        assertEquals("unknown_method", send("shell").error())
    }
}
