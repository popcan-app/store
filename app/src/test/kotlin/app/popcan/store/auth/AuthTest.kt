package app.popcan.store.auth

import app.popcan.store.play.FakeEngine
import app.popcan.store.play.GuardEngine
import app.popcan.store.play.PlayCatalog
import app.popcan.store.play.PlayFixtures
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Mode
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.session.AuthenticatedSession
import com.aurora.gplayapi.session.PlaySession
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthTest {
    private class MemoryVault : Vault {
        val values = HashMap<String, ByteArray>()
        var broken = false

        override fun read(name: String) = values[name]

        override fun write(name: String, value: ByteArray) {
            if (broken) throw IOException("full")
            values[name] = value
        }

        override fun clear() {
            if (broken) throw IOException("busy")
            values.clear()
        }
    }

    private class FakeAccounts : DeviceAccounts<String> {
        var names = listOf("owner@example.com")
        var answer: (String?) -> TokenAnswer<String> = { TokenAnswer.Granted(if (it == null) "token-1" else "token-2") }
        val rejected = ArrayList<String?>()

        override fun emails() = names

        override suspend fun token(email: String, rejected: String?): TokenAnswer<String> {
            this.rejected += rejected
            return answer(rejected)
        }
    }

    private class FakeMaker : SessionMaker {
        var refused: String? = null
        var anonymous = 0
        var accounts = 0
        var current = true
        var failure: Exception? = null
        var pause: CompletableDeferred<Unit>? = null

        override suspend fun anonymous() = PlayFixtures.anonymous().also { anonymous++ }

        override suspend fun account(email: String, token: String): AuthenticatedSession {
            accounts++
            pause?.await()
            failure?.let { throw it }
            if (token == refused) throw PlayException.Unauthorized(401, "owner@example.com")
            return PlayFixtures.account(email, token)
        }

        override suspend fun signedIn(credentials: Credentials): AuthenticatedSession {
            accounts++
            pause?.await()
            failure?.let { throw it }
            return PlayFixtures.account(credentials.email, "minted-$accounts", credentials.token)
        }

        override fun isCurrent(session: PlaySession) = current
    }

    private val vault = MemoryVault()
    private val accounts = FakeAccounts()
    private val maker = FakeMaker()
    private val flow = SignInFlow({ 0 })
    private var switches = 0

    private fun auth() = Auth(vault, accounts, maker, flow) { switches++ }

    private fun Auth<String>.mode() = status().getValue("mode").jsonPrimitive.content

    private fun code(block: suspend () -> Unit): ErrorCode =
        assertThrows(StoreException::class.java) { runBlocking { block() } }.code

    private fun signIn(auth: Auth<String>, email: String = "owner@example.com") = runBlocking {
        val ticket = (auth.select(Mode.MANUAL, null, false) as Selection.SignIn).ticket
        assertTrue(flow.take(ticket))
        auth.completeSignIn(ticket) { Credentials(email, "aas-secret") }
    }

    @Test
    fun nothingReachesTheNetworkBeforeAModeIsChosen() {
        val auth = auth()
        val engine = FakeEngine { PlayFixtures.ok(ByteArray(0)) }
        val catalog = PlayCatalog(GuardEngine(engine, auth::mayUseNetwork), auth, emptyList()) { PlayFixtures.locale }
        assertEquals("none", auth.mode())
        assertFalse(auth.mayUseNetwork())
        assertEquals(ErrorCode.MODE_REQUIRED, code { catalog.search("notes", null) })
        assertEquals(ErrorCode.MODE_REQUIRED, code { catalog.details(listOf("com.example.one")) })
        assertEquals(ErrorCode.MODE_REQUIRED, code { catalog.delivery("com.example.one", 1, null) })
        assertTrue(engine.requests.isEmpty())
        assertEquals(0, maker.anonymous + maker.accounts)
        assertTrue(accounts.rejected.isEmpty())
    }

    @Test
    fun anonymousModeIsKeptAndForgotten() = runBlocking {
        val auth = auth()
        auth.select(Mode.ANONYMOUS, null, false)
        assertEquals(0, maker.anonymous)
        auth.session()
        auth.session()
        assertEquals(1, maker.anonymous)
        val restarted = auth()
        restarted.session()
        assertEquals(1, maker.anonymous)
        restarted.select(Mode.NONE, null, false)
        assertTrue(vault.values.isEmpty())
        assertFalse(restarted.mayUseNetwork())
        assertEquals("none", auth().mode())
    }

    @Test
    fun microgNeedsAnAccountOnTheDevice() {
        val auth = auth()
        assertEquals(ErrorCode.ACCOUNT_UNKNOWN, code { auth.select(Mode.MICROG, "other@example.com", false) })
        accounts.names = listOf("a@example.com", "b@example.com")
        assertEquals(ErrorCode.ACCOUNT_REQUIRED, code { auth.select(Mode.MICROG, null, false) })
        accounts.names = emptyList()
        assertEquals(ErrorCode.ACCOUNT_UNKNOWN, code { auth.select(Mode.MICROG, null, false) })
        assertEquals("none", auth.mode())
    }

    @Test
    fun microgConsentSwitchesNothing() = runBlocking {
        val auth = auth()
        accounts.answer = { TokenAnswer.Consent("screen") }
        assertEquals("screen", (auth.select(Mode.MICROG, null, false) as Selection.Consent).screen)
        assertEquals("none", auth.mode())
        assertEquals(0, maker.accounts)
        accounts.answer = { TokenAnswer.Granted("token-1") }
        assertEquals(Selection.Selected, auth.select(Mode.MICROG, null, false))
        assertEquals("microg", auth.mode())
    }

    @Test
    fun rejectedMicrogTokenIsReplacedWithoutANewCheckin() = runBlocking {
        val auth = auth()
        auth.select(Mode.MICROG, null, false)
        val old = auth.session() as AuthenticatedSession
        auth.replace(old)
        val renewed = auth.session() as AuthenticatedSession
        assertEquals("token-2", renewed.authToken)
        assertEquals(old.gsfId, renewed.gsfId)
        assertEquals(listOf(null, "token-1"), accounts.rejected)
        assertEquals(1, maker.accounts)
        auth.replace(old)
        assertEquals(2, accounts.rejected.size)
        accounts.answer = { TokenAnswer.Consent("screen") }
        assertEquals(ErrorCode.CONSENT_REQUIRED, code { auth.replace(renewed) })
    }

    @Test
    fun failedMicrogSelectionSaysWhyAndNothingElse() {
        val auth = auth()
        maker.failure = IOException("owner@example.com")
        assertEquals(ErrorCode.NETWORK, code { auth.select(Mode.MICROG, null, false) })
        maker.failure = PlayException.ServerError(503, "owner@example.com")
        assertEquals(ErrorCode.UPSTREAM, code { auth.select(Mode.MICROG, null, false) })
        assertEquals("none", auth.mode())
        assertFalse(auth.mayUseNetwork())
    }

    @Test
    fun staleMicrogTokenIsReplacedDuringTheSelection() = runBlocking {
        val auth = auth()
        maker.refused = "token-1"
        assertEquals(Selection.Selected, auth.select(Mode.MICROG, null, false))
        assertEquals(listOf(null, "token-1"), accounts.rejected)
        assertEquals("token-2", (auth.session() as AuthenticatedSession).authToken)
        auth.select(Mode.NONE, null, false)
        accounts.answer = { TokenAnswer.Granted("token-1") }
        assertEquals(ErrorCode.SIGN_IN_REQUIRED, code { auth.select(Mode.MICROG, null, false) })
        assertEquals("none", auth.mode())
    }

    @Test
    fun manualSignInKeepsTheTokenToItself() = runBlocking {
        val auth = auth()
        signIn(auth)
        assertEquals("manual", auth.mode())
        assertEquals(SignInState.DONE, flow.state)
        assertFalse("aas-secret" in auth.status().toString() || "minted" in auth.status().toString())
        assertFalse("aas-secret" in auth.session().toString())
        assertEquals(Selection.Selected, auth.select(Mode.MANUAL, "owner@example.com", false))
        assertTrue(auth.select(Mode.MANUAL, "other@example.com", false) is Selection.SignIn)
        assertEquals("manual", auth.mode())
        auth.select(Mode.ANONYMOUS, null, false)
        assertFalse("aas-secret" in vault.values.values.single().decodeToString())
    }

    @Test
    fun failedSignInChangesNothing() = runBlocking {
        val auth = auth()
        maker.failure = PlayException.Unauthorized(403, "aas-secret")
        signIn(auth)
        assertEquals("none", auth.mode())
        assertEquals(SignInState.FAILED, flow.state)
        assertEquals(ErrorCode.SIGN_IN_FAILED, flow.error)
        assertTrue(vault.values.isEmpty())
    }

    @Test
    fun switchingOffWinsOverARunningSignIn() = runBlocking {
        val auth = auth()
        val gate = CompletableDeferred<Unit>()
        maker.pause = gate
        val ticket = (auth.select(Mode.MANUAL, null, false) as Selection.SignIn).ticket
        flow.take(ticket)
        val running = async(start = CoroutineStart.UNDISPATCHED) { auth.completeSignIn(ticket) { Credentials("owner@example.com", "aas-secret") } }
        assertTrue(auth.mayUseNetwork())
        auth.select(Mode.NONE, null, false)
        assertFalse(auth.mayUseNetwork())
        gate.complete(Unit)
        running.await()
        assertEquals("none", auth.mode())
        assertTrue(vault.values.isEmpty())
        assertFalse(auth.mayUseNetwork())
    }

    @Test
    fun cancelledSignInNeverSendsTheToken() = runBlocking {
        val auth = auth()
        var exchanged = 0
        val ticket = (auth.select(Mode.MANUAL, null, false) as Selection.SignIn).ticket
        flow.take(ticket)
        auth.select(Mode.NONE, null, false)
        auth.completeSignIn(ticket) { exchanged++; Credentials("owner@example.com", "aas-secret") }
        assertEquals(0, exchanged)
        val second = (auth.select(Mode.MANUAL, null, false) as Selection.SignIn).ticket
        flow.take(second)
        auth.completeSignIn(second) { flow.cancel(); Credentials("owner@example.com", "aas-secret") }
        assertEquals(0, maker.accounts)
    }

    @Test
    fun switchingOffWinsOverARunningSelection() = runBlocking {
        val auth = auth()
        val gate = CompletableDeferred<Unit>()
        maker.pause = gate
        val running = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { auth.select(Mode.MICROG, null, false) }.exceptionOrNull()
        }
        maker.pause = null
        auth.select(Mode.NONE, null, false)
        gate.complete(Unit)
        assertEquals(ErrorCode.CANCELLED, (running.await() as StoreException).code)
        assertEquals("none", auth.mode())
    }

    @Test
    fun brokenStorageSelectsNothingAndStillSwitchesOff() = runBlocking {
        val auth = auth()
        vault.broken = true
        assertEquals(ErrorCode.STORAGE, code { auth.select(Mode.ANONYMOUS, null, false) })
        assertEquals("none", auth.mode())
        vault.broken = false
        auth.select(Mode.ANONYMOUS, null, false)
        for (damaged in listOf("", "{}", "[]", """{"v":1,"mode":"manual","email":"owner@example.com"}""", """{"v":2,"mode":"anonymous"}""", """{"v":1,"mode":"anonymous","anonymous":7}""")) {
            vault.values["auth"] = damaged.encodeToByteArray()
            assertEquals(damaged, "none", auth().mode())
        }
    }

    @Test
    fun switchingOffStopsEverythingEvenWhenTheFileStays() = runBlocking {
        val auth = auth()
        auth.select(Mode.ANONYMOUS, null, false)
        vault.broken = true
        assertEquals(ErrorCode.STORAGE, code { auth.select(Mode.NONE, null, false) })
        assertFalse(auth.mayUseNetwork())
        assertEquals(2, switches)
    }

    @Test
    fun switchesAreReported() = runBlocking {
        val auth = auth()
        auth.select(Mode.ANONYMOUS, null, false)
        auth.session()
        assertEquals(1, switches)
        auth.select(Mode.NONE, null, false)
        assertEquals(2, switches)
        assertNull(vault.read("auth"))
    }
}
