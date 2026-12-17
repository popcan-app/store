package app.popcan.store.auth

import app.popcan.store.Fuzz
import app.popcan.store.play.FakeEngine
import app.popcan.store.play.PlayFixtures
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.net.HttpResponse
import com.aurora.gplayapi.net.RequestBody
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInTest {
    private var now = 1000L
    private val flow = SignInFlow({ now })

    @Test
    fun pagesStayOnTheSignInHost() {
        for (good in listOf(SignInPolicy.START, "https://accounts.google.com/v3/signin?continue=https://example.com|x", "https://ACCOUNTS.google.com/")) {
            assertTrue(good, SignInPolicy.isPage(good))
        }
        val bad = listOf(
            "http://accounts.google.com/", "https://accounts.google.com.example.com/", "https://accounts.google.com@example.com/",
            "https://example.com/accounts.google.com", "https://accounts.google.com:8443/", "https://myaccount.google.com/",
            "javascript:alert(1)", "data:text/html,x", "file:///data/x", "content://x", "intent://accounts.google.com/#Intent;end",
            "https:\\\\accounts.google.com\\", "https://accounts.google.com\\@example.com/", "", "about:blank",
            "https://accounts.google.com%2eexample.com/",
        )
        for (url in bad) assertFalse(url, SignInPolicy.isPage(url))
        assertTrue(SignInPolicy.isResource("https://www.gstatic.com/a.js"))
        for (url in listOf("https://example.com/a.js", "https://gstatic.com.example.com/", "http://www.gstatic.com/a.js", "wss://accounts.google.com/")) {
            assertFalse(url, SignInPolicy.isResource(url))
        }
    }

    @Test
    fun tokenIsReadFromCookies() {
        assertEquals("oauth2_4/abc=", SignInPolicy.token("a=b; oauth_token=oauth2_4/abc=; c=d"))
        for (bad in listOf(null, "", "a=b", "oauth_token=", "xoauth_token=abc", "oauth_token=a b", "oauth_token=${"a".repeat(5000)}")) {
            assertNull(bad, SignInPolicy.token(bad))
        }
    }

    @Test
    fun ticketOpensOneScreenForALimitedTime() {
        val ticket = flow.begin()
        var closed = 0
        assertFalse(flow.attach("guess") { closed++ })
        assertFalse(flow.attach(null) { closed++ })
        assertTrue(flow.attach(ticket) { closed++ })
        now += SignInFlow.LIFETIME_MILLIS
        assertEquals(SignInState.FAILED, flow.state)
        assertEquals(ErrorCode.TIMEOUT, flow.error)
        assertEquals(1, closed)
        assertFalse(flow.take(ticket))
    }

    @Test
    fun tokenIsTakenOnce() {
        val ticket = flow.begin()
        assertTrue(flow.take(ticket))
        assertFalse(flow.take(ticket))
        assertFalse(flow.finish("other", null))
        assertTrue(flow.finish(ticket, null))
        assertEquals(SignInState.DONE, flow.state)
        assertFalse(flow.finish(ticket, null))
    }

    @Test
    fun newSignInClosesTheOldScreen() {
        val first = flow.begin()
        var closed = false
        flow.attach(first) { closed = true }
        val second = flow.begin()
        assertNotEquals(first, second)
        assertTrue(closed)
        assertFalse(flow.isOpen(first))
        flow.cancel(first)
        assertTrue(flow.isOpen(second))
        flow.cancel()
        assertEquals(SignInState.IDLE, flow.state)
    }

    @Test
    fun exchangeSendsTheTokenInTheBodyOnly() = runBlocking {
        val engine = FakeEngine { PlayFixtures.ok(PlayFixtures.resource("auth.txt")) }
        val credentials = TokenExchange(engine) { PlayFixtures.locale }.exchange("oauth2_4/secret")
        assertEquals("owner@example.com", credentials.email)
        assertEquals("aas_et/INVENTED-token_1=", credentials.token)
        val request = engine.requests.single()
        assertEquals("https://android.clients.google.com/auth", request.url)
        assertTrue(request.query.isEmpty())
        assertEquals("oauth2_4/secret", (request.body as RequestBody.Form).fields["Token"])
    }

    @Test
    fun refusedExchangeSaysNothing() {
        for ((status, expected) in mapOf(403 to ErrorCode.SIGN_IN_FAILED, 429 to ErrorCode.RATE_LIMITED, 503 to ErrorCode.UPSTREAM, 200 to ErrorCode.SIGN_IN_FAILED)) {
            val engine = FakeEngine { HttpResponse(status, "Error=BadAuthentication owner@example.com".encodeToByteArray()) }
            val e = assertThrows(StoreException::class.java) { runBlocking { TokenExchange(engine) { PlayFixtures.locale }.exchange("x") } }
            assertEquals(expected, e.code)
            assertFalse("owner" in e.stackTraceToString())
        }
    }

    @Test
    fun playCertificateIsGooglesPublicOne() {
        val digest = java.security.MessageDigest.getInstance("SHA-1").digest(MicrogAccounts.PLAY_CERTIFICATE)
        assertEquals("38918a453d07199354f8b19af05ec6562ced5788", digest.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun fuzz() {
        Fuzz.text("page", listOf(SignInPolicy.START, "https://accounts.google.com/a?b#c", "https://accounts.google.com@example.com/")) { input ->
            if (SignInPolicy.isPage(input)) {
                assertTrue(input, input.lowercase().removePrefix("https://").takeWhile { it !in "/?#" }.removeSuffix(":443").trimEnd(':') == SignInPolicy.HOST)
            }
        }
        Fuzz.text("cookies", listOf("a=b; oauth_token=oauth2_4/abc; c=d")) { input ->
            SignInPolicy.token(input)?.let { token -> assertTrue(token.all { it in '!'..'~' && it != ';' }) }
        }
        Fuzz.bytes("auth", listOf(PlayFixtures.resource("auth.txt"))) { input ->
            TokenExchange.parse(input)?.let { assertTrue(Names.isEmail(it.email) && it.token.none { c -> c <= ' ' }) }
        }
    }
}
