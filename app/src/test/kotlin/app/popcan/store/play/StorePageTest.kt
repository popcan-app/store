package app.popcan.store.play

import app.popcan.store.Fuzz
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.ResponseEncoder
import app.popcan.store.protocol.ReviewSort
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.Support
import com.aurora.gplayapi.net.HttpResponse
import com.aurora.gplayapi.net.RequestBody
import com.aurora.gplayapi.session.PlaySession
import java.net.URLDecoder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StorePageTest {
    private val name = "com.example.one"

    private fun catalog(engine: FakeEngine, session: PlaySession = PlayFixtures.anonymous()): PlayCatalog {
        val sessions = object : Sessions {
            override suspend fun session() = session

            override suspend fun replace(rejected: PlaySession) = Unit
        }
        return PlayCatalog(GuardEngine(engine) { true }, sessions, listOf("arm64-v8a")) { PlayFixtures.locale }
    }

    private fun page(pad: String = "", many: Int = 1): StoreApp = runBlocking {
        catalog(FakeEngine { PlayFixtures.ok(PlayFixtures.items(PlayFixtures.listed(name, pad, many))) }).details(listOf(name)).single()
    }

    private fun reviews(payload: String?, page: String? = null): ReviewPage = runBlocking {
        catalog(FakeEngine { PlayFixtures.ok(PlayFixtures.reviews(name, payload)) }).reviews(name, ReviewSort.NEWEST, page)
    }

    private fun code(block: () -> Unit): ErrorCode = assertThrows(StoreException::class.java) { block() }.code

    @Test
    fun detailsOfOneAppFillTheWholePage() {
        val json = page().details(full = true)
        val expected = """
            {
              "ads": true,
              "inAppPurchases": "$1.00 - $9.00",
              "ageRating": {"title": "Rated for 7+", "reason": "Mild violence", "description": "Users interact"},
              "stars": [5, 4, 6, 15, 70],
              "contact": {
                "email": "help@example.com",
                "website": "https://example.com",
                "address": "1 Example Street\nExample Town",
                "phone": "+1 555 0100"
              },
              "privacyPolicy": "https://example.com/privacy",
              "permissions": ["android.permission.CAMERA"],
              "dataSafety": {
                "shared": {"title": "No data shared", "items": []},
                "collected": {
                  "title": "Data collected",
                  "description": "Data this app may collect",
                  "items": [{"category": "Location", "name": "Approximate location", "purpose": "App functionality", "optional": true}]
                },
                "security": [{"title": "Data is encrypted in transit", "description": "A secure connection"}],
                "accountDeletion": "https://example.com/delete"
              }
            }
        """
        val wanted = Json.parseToJsonElement(expected) as JsonObject
        assertEquals(wanted, JsonObject(json.filterKeys { it in wanted }))
        assertEquals(JsonPrimitive("1M"), json["downloads"])
        assertEquals(JsonPrimitive(1_000_000), json["downloadCount"])
        val several = page().details(full = false)
        assertTrue(wanted.keys.none { it in several } && "downloads" in several)
    }

    @Test
    fun whatPlayDoesNotSayIsLeftOut() {
        val app = checkNotNull(PlayMapper.app(App(packageName = name)))
        val json = app.details(full = true)
        assertEquals(JsonPrimitive(false), json["ads"])
        val optional = setOf(
            "downloads", "downloadCount", "inAppPurchases", "ageRating", "stars", "contact", "privacyPolicy", "permissions", "dataSafety",
        )
        assertEquals(emptySet<String>(), json.keys intersect optional)
        assertTrue(app.card().keys.containsAll(setOf("icon", "developer", "rating", "ratings", "free", "price")))
    }

    @Test
    fun searchCardsCarryDownloads() = runBlocking {
        val engine = FakeEngine {
            PlayFixtures.ok(if (it.url.endsWith("getItems")) PlayFixtures.items(PlayFixtures.listed(name)) else PlayFixtures.resource("search.txt"))
        }
        val card = catalog(engine).search("notes", null).apps.first { it.packageName == name }.card()
        assertEquals(JsonPrimitive("1M"), card["downloads"])
        assertEquals(JsonPrimitive(4.5f), card["rating"])
        assertFalse("permissions" in card)
        assertEquals("5M", PlayMapper.app(App(packageName = name, downloadString = "5M+"))?.downloads)
    }

    @Test
    fun hostileSizesFitTheAnswer() {
        val app = page(pad = "\u4e16\u0000\"".repeat(20_000), many = 400)
        val listing = app.listing
        assertTrue(app.downloads.length <= StoreApp.MAX_DOWNLOADS)
        assertEquals(Listing.MAX_PERMISSIONS, listing.permissions.size)
        assertEquals(Listing.MAX_DATA, checkNotNull(listing.collected).items.size)
        assertEquals(Listing.MAX_PRACTICES, listing.security.size)
        assertTrue(listing.ageRating.reason.length == Listing.MAX_REASON && listing.developer.address.length <= Listing.MAX_REASON)
        assertFalse("\\u0000" in app.details(full = true).toString())
        val answer = ResponseEncoder.result("a", JsonObject(mapOf("apps" to JsonArray(listOf(app.details(full = true))))))
        assertTrue("${answer.size}", answer.size in 100_000..Protocol.MAX_RESPONSE_BYTES)
    }

    @Test
    fun onlyWebAddressesBecomeLinks() {
        for (url in listOf("https://example.com/a?b=c#d", "http://example.com")) assertEquals(url, DownloadUrls.link(url))
        val refused = listOf(
            "", "example.com", "javascript:alert(1)", "intent://example.com", "file:///etc/hosts", "https://a@example.com",
            "https://localhost", "https://example.com/\u202e", "https://example.com/a b", "https://example.com/${"a".repeat(1024)}",
        )
        for (url in refused) assertEquals(url, "", DownloadUrls.link(url))
    }

    @Test
    fun theSchemeOfALinkMayHaveCapitals() {
        val app = checkNotNull(PlayMapper.app(App(packageName = name, developerWebsite = " HTTP://Example.com/A ", privacyPolicyUrl = "Https://example.com")))
        assertEquals("http://Example.com/A", app.listing.developer.website)
        assertEquals("https://example.com", app.listing.privacyPolicy)
    }

    @Test
    fun aBrokenAddressDoesNotHideTheSupportOne() {
        val app = App(packageName = name, developerEmail = "write to us", support = Support(developerEmail = "help@example.com"))
        assertEquals("help@example.com", PlayMapper.app(app)?.listing?.developer?.email)
    }

    private val full = """["id-1",["Example reader",[null,2]],4,null,"Useful\nevery day",[1700000000,5],12,["Example","Thank you",[1700000100,0]],null,null,"1.2"]"""

    @Test
    fun reviewsCarryEveryField() {
        val page = reviews("""[[$full,["id-2",["Other reader"],1,null,null,null,0]],[null,"NEXT_page-2"],null]""")
        val expected = """
            {
              "author": "Example reader", "stars": 4, "time": 1700000000000, "text": "Useful\nevery day", "version": "1.2", "helpful": 12,
              "reply": {"text": "Thank you", "time": 1700000100000}
            }
        """
        assertEquals(Json.parseToJsonElement(expected), page.reviews[0].json())
        assertEquals(Json.parseToJsonElement("""{"author":"Other reader","stars":1}"""), page.reviews[1].json())
        assertEquals("NEXT_page-2", page.next)
        assertEquals(Review("", 5, 0, "", "2.0", 0, "", 0), reviews("""[[["id",null,5,{"11":"2.0"}]]]""").reviews.single())
    }

    @Test
    fun reviewsAskTheWebsiteWithoutTheAccount() = runBlocking {
        for ((sort, number) in mapOf(ReviewSort.HELPFUL to 1, ReviewSort.NEWEST to 2)) {
            val engine = FakeEngine { PlayFixtures.ok(PlayFixtures.reviews(name, "[[]]")) }
            catalog(engine, PlayFixtures.account()).reviews(name, sort, "abc_-")
            val request = engine.requests.single()
            assertEquals("https://play.google.com/_/PlayStoreUi/data/batchexecute", request.url)
            assertFalse(request.headers.keys.any { it.equals("authorization", true) || it.equals("cookie", true) || it.startsWith("X-DFE", true) })
            val form = URLDecoder.decode((request.body as RequestBody.Bytes).bytes.decodeToString(), "UTF-8").removePrefix("f.req=")
            assertFalse("owner" in form || "auth-1" in form)
            val call = ((Json.parseToJsonElement(form) as JsonArray)[0] as JsonArray)[0] as JsonArray
            assertEquals(JsonPrimitive("oCPfdb"), call[0])
            val argument = """[null,[2,$number,[20,null,"abc_-"],null,[null,null,null,null,null,null,null,null,null]],["$name",7]]"""
            assertEquals(argument, (call[1] as JsonPrimitive).content)
            assertEquals(JsonNull, call[2])
        }
    }

    @Test
    fun anAppWithoutReviewsIsNotAFailure() {
        assertEquals(ReviewPage(emptyList(), null), reviews("[null,null,[[null,[[1800],null,[72000]]]]]"))
        assertEquals(ErrorCode.UPSTREAM, code { reviews(null) })
        assertEquals(ErrorCode.UPSTREAM, code { reviews("""{"a":1}""") })
        val limited = catalog(FakeEngine { HttpResponse(429, ByteArray(0)) })
        assertEquals(ErrorCode.RATE_LIMITED, code { runBlocking { limited.reviews(name, ReviewSort.HELPFUL, null) } })
    }

    @Test
    fun aRefusalOfTheWebsiteIsNotAboutTheAccount() {
        for (status in listOf(401, 403, 404)) {
            val refused = catalog(FakeEngine { HttpResponse(status, ByteArray(0)) }, PlayFixtures.account())
            assertEquals(ErrorCode.UPSTREAM, code { runBlocking { refused.reviews(name, ReviewSort.HELPFUL, null) } })
            assertEquals(ErrorCode.UPSTREAM, code { runBlocking { refused.search("notes", null) } })
        }
    }

    @Test
    fun hostileReviewsAreCapped() {
        assertEquals(ErrorCode.UPSTREAM, code { reviews("[".repeat(200_000)) })
        val long = "\u4e16\\u0000".repeat(30_000)
        val review = """["id",["$long"],5,null,"$long",[9999999999999,0],-3,["x","$long",[-1,0]],null,null,"$long"]"""
        val page = reviews("[[${List(40) { review }.joinToString(",")}],[null,\"same\"]]", page = "same")
        assertEquals(Protocol.MAX_REVIEWS, page.reviews.size)
        assertNull(page.next)
        val first = page.reviews[0]
        assertTrue(first.text.length == PlayReviews.MAX_TEXT && first.reply.length == PlayReviews.MAX_TEXT && first.author.length == StoreApp.MAX_NAME)
        assertTrue(first.time == 0L && first.replyTime == 0L && first.helpful == 0L && first.text.none { it.isISOControl() })
        val answer = JsonObject(mapOf("reviews" to JsonArray(page.reviews.map { it.json() })))
        assertNotNull(Json.parseToJsonElement(ResponseEncoder.result("a", answer).decodeToString()).let { (it as JsonObject)["result"] })
        val odd = """[[["id",["a"],0],["id",["a"],6],["id",["a"],"5"],7,null,[],$full],[null,"a\"]"]]"""
        assertEquals(listOf(4), reviews(odd).reviews.map { it.stars })
        assertNull(reviews(odd).next)
    }

    @Test
    fun fuzz() {
        fun tolerated(block: () -> Unit) = try {
            block()
        } catch (_: StoreException) {
            Unit
        }
        Fuzz.text("review-page", listOf("[[$full],[null,\"NEXT\"]]")) { payload ->
            tolerated {
                val page = reviews(payload)
                assertTrue(page.reviews.size <= Protocol.MAX_REVIEWS && page.reviews.all { it.stars in 1..5 && it.text.length <= PlayReviews.MAX_TEXT })
                assertTrue(page.next?.let(Names::isPageToken) != false)
            }
        }
        Fuzz.bytes("listing", listOf(PlayFixtures.items(PlayFixtures.listed(name)))) { input ->
            tolerated {
                val apps = runBlocking { catalog(FakeEngine { PlayFixtures.ok(input) }).details(listOf(name)) }
                for (listing in apps.map { it.listing }) {
                    assertTrue(listing.permissions.all(Names::isPermission) && listing.stars.all { it >= 0 })
                    assertTrue(listOf(listing.privacyPolicy, listing.developer.website).all { it == DownloadUrls.link(it) })
                    assertTrue(listing.developer.email.isEmpty() || Names.isEmail(listing.developer.email))
                }
            }
        }
    }
}
