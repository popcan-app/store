package app.popcan.store.auth

import app.popcan.store.play.PlayMapper
import app.popcan.store.play.Sessions
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Mode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.session.AnonymousSession
import com.aurora.gplayapi.session.AuthenticatedSession
import com.aurora.gplayapi.session.PlaySession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

sealed interface TokenAnswer<out C> {
    class Granted(val token: String) : TokenAnswer<Nothing>

    class Consent<C>(val screen: C) : TokenAnswer<C>
}

interface DeviceAccounts<C> {
    fun emails(): List<String>

    suspend fun token(email: String, rejected: String?): TokenAnswer<C>
}

interface SessionMaker {
    suspend fun anonymous(): AnonymousSession

    suspend fun account(email: String, token: String): AuthenticatedSession

    suspend fun signedIn(credentials: Credentials): AuthenticatedSession

    fun isCurrent(session: PlaySession): Boolean
}

sealed interface Selection<out C> {
    data object Selected : Selection<Nothing>

    class Consent<C>(val screen: C) : Selection<C>

    class SignIn(val ticket: String) : Selection<Nothing>
}

class Auth<C>(
    private val vault: Vault,
    private val accounts: DeviceAccounts<C>,
    private val maker: SessionMaker,
    private val flow: SignInFlow,
    private val onSwitch: () -> Unit,
) : Sessions {
    private class State(val mode: Mode, val email: String?, val session: PlaySession?)

    private val lock = Any()
    private val minting = Mutex()
    private val asking = ArrayList<Int>()
    private var loaded: State? = null
    private var epoch = 0

    fun mayUseNetwork(): Boolean = synchronized(lock) { state().mode != Mode.NONE || epoch in asking }

    fun status(): JsonObject {
        val state = state()
        val names = accounts.emails().filter(Names::isEmail).distinct().take(Protocol.MAX_ACCOUNTS)
        val signIn = flow.state
        val failure = flow.error
        return buildJsonObject {
            put("mode", JsonPrimitive(state.mode.wire))
            put("account", state.email?.let(::JsonPrimitive) ?: JsonNull)
            put("accounts", JsonArray(names.map(::JsonPrimitive)))
            put(
                "signIn",
                buildJsonObject {
                    put("state", JsonPrimitive(signIn.wire))
                    if (failure != null) put("error", JsonPrimitive(failure.wire))
                },
            )
        }
    }

    suspend fun select(mode: Mode, account: String?, signIn: Boolean): Selection<C> {
        when (mode) {
            Mode.NONE -> {
                flow.cancel()
                commit(null, State(Mode.NONE, null, null))
                return Selection.Selected
            }
            Mode.ANONYMOUS -> {
                flow.cancel()
                if (state().mode != mode) commit(null, State(mode, null, null))
                return Selection.Selected
            }
            Mode.MICROG -> {
                val names = accounts.emails()
                val email = account ?: names.singleOrNull()
                if (email == null) {
                    throw StoreException(if (names.isEmpty()) ErrorCode.ACCOUNT_UNKNOWN else ErrorCode.ACCOUNT_REQUIRED)
                }
                if (email !in names) throw StoreException(ErrorCode.ACCOUNT_UNKNOWN)
                val started = currentEpoch()
                return when (val answer = accounts.token(email, null)) {
                    is TokenAnswer.Consent -> Selection.Consent(answer.screen)
                    is TokenAnswer.Granted -> {
                        val session = PlayMapper.mapped {
                            asked(started) {
                                try {
                                    maker.account(email, answer.token)
                                } catch (_: PlayException.Unauthorized) {
                                    when (val renewed = accounts.token(email, answer.token)) {
                                        is TokenAnswer.Consent -> return Selection.Consent(renewed.screen)
                                        is TokenAnswer.Granted -> maker.account(email, renewed.token)
                                    }
                                }
                            }
                        }
                        flow.cancel()
                        commit(started, State(mode, email, session))
                        Selection.Selected
                    }
                }
            }
            Mode.MANUAL -> {
                val state = state()
                if (!signIn && state.mode == mode && (account == null || account == state.email)) return Selection.Selected
                return Selection.SignIn(flow.begin())
            }
        }
    }

    suspend fun completeSignIn(ticket: String, exchange: suspend () -> Credentials) {
        val started = currentEpoch()
        val failure = try {
            asked(started) {
                if (!flow.isExchanging(ticket)) return
                val credentials = exchange()
                if (!flow.isExchanging(ticket)) return
                val session = maker.signedIn(credentials)
                if (!flow.isExchanging(ticket)) return
                commit(started, State(Mode.MANUAL, credentials.email, session))
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlayException.Unauthorized) {
            ErrorCode.SIGN_IN_FAILED
        } catch (e: Exception) {
            PlayMapper.failure(e).code
        }
        flow.finish(ticket, failure)
    }

    override suspend fun session(): PlaySession {
        usable(state())?.let { return it }
        return minting.withLock {
            val started = currentEpoch()
            val state = state()
            usable(state)?.let { return@withLock it }
            val session = when (state.mode) {
                Mode.NONE -> throw StoreException(ErrorCode.MODE_REQUIRED)
                Mode.ANONYMOUS -> maker.anonymous()
                Mode.MICROG -> maker.account(state.name(), microgToken(state.name(), null))
                Mode.MANUAL -> maker.signedIn(state.credentials())
            }
            commit(started, State(state.mode, state.email, session))
            session
        }
    }

    override suspend fun replace(rejected: PlaySession) {
        minting.withLock {
            val started = currentEpoch()
            val state = state()
            if (state.mode == Mode.NONE) throw StoreException(ErrorCode.MODE_REQUIRED)
            if (state.session != null && !sameToken(state.session, rejected)) return
            val session = when (state.mode) {
                Mode.NONE, Mode.ANONYMOUS -> maker.anonymous()
                Mode.MICROG -> {
                    val old = state.session as? AuthenticatedSession
                    val token = microgToken(state.name(), old?.authToken)
                    old?.takeIf(maker::isCurrent)?.copy(authToken = token) ?: maker.account(state.name(), token)
                }
                Mode.MANUAL -> maker.signedIn(state.credentials())
            }
            commit(started, State(state.mode, state.email, session))
        }
    }

    private fun usable(state: State): PlaySession? {
        if (state.mode == Mode.NONE) throw StoreException(ErrorCode.MODE_REQUIRED)
        return state.session?.takeIf(maker::isCurrent)
    }

    private fun sameToken(a: PlaySession, b: PlaySession): Boolean =
        a.gsfId == b.gsfId && (a as? AuthenticatedSession)?.authToken == (b as? AuthenticatedSession)?.authToken

    private suspend fun microgToken(email: String, rejected: String?): String =
        when (val answer = accounts.token(email, rejected)) {
            is TokenAnswer.Granted -> answer.token
            is TokenAnswer.Consent -> throw StoreException(ErrorCode.CONSENT_REQUIRED)
        }

    private fun State.name(): String = email ?: throw StoreException(ErrorCode.SIGN_IN_REQUIRED)

    private fun State.credentials(): Credentials {
        val token = (session as? AuthenticatedSession)?.aasToken ?: throw StoreException(ErrorCode.SIGN_IN_REQUIRED)
        return Credentials(name(), token)
    }

    private inline fun <T> asked(started: Int, block: () -> T): T {
        synchronized(lock) { asking.add(started) }
        try {
            return block()
        } finally {
            synchronized(lock) { asking.remove(element = started) }
        }
    }

    private fun currentEpoch(): Int = synchronized(lock) { epoch }

    private fun state(): State = synchronized(lock) { loaded ?: load().also { loaded = it } }

    private fun commit(started: Int?, next: State) {
        var switched = false
        try {
            synchronized(lock) {
                val before = state()
                if (started != null && started != epoch) throw StoreException(ErrorCode.CANCELLED)
                switched = started == null || before.mode != next.mode || before.email != next.email
                if (next.mode == Mode.NONE) loaded = next
                if (switched) epoch++
                try {
                    if (next.mode == Mode.NONE) vault.clear() else vault.write(ENTRY, encode(next))
                } catch (e: Exception) {
                    throw StoreException(ErrorCode.STORAGE, e)
                }
                loaded = next
            }
        } finally {
            if (switched) onSwitch()
        }
    }

    private fun load(): State = vault.read(ENTRY)?.let(::decode) ?: State(Mode.NONE, null, null)

    private fun encode(state: State): ByteArray = buildJsonObject {
        put("v", JsonPrimitive(1))
        put("mode", JsonPrimitive(state.mode.wire))
        state.email?.let { put("email", JsonPrimitive(it)) }
        when (val session = state.session) {
            is AuthenticatedSession -> put("account", Json.encodeToJsonElement(AuthenticatedSession.serializer(), session))
            is AnonymousSession -> put("anonymous", Json.encodeToJsonElement(AnonymousSession.serializer(), session))
            null -> Unit
        }
    }.toString().encodeToByteArray()

    private fun decode(bytes: ByteArray): State? = try {
        val root = Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject
        val mode = Mode.of((root?.get("mode") as? JsonPrimitive)?.content.orEmpty())
        val email = (root?.get("email") as? JsonPrimitive)?.content
        val account = root?.get("account")?.let { Json.decodeFromJsonElement(AuthenticatedSession.serializer(), it) }
        val anonymous = root?.get("anonymous")?.let { Json.decodeFromJsonElement(AnonymousSession.serializer(), it) }
        when {
            (root?.get("v") as? JsonPrimitive)?.content != "1" -> null
            mode == Mode.ANONYMOUS -> State(mode, null, anonymous)
            mode == Mode.MICROG && email != null -> State(mode, email, account)
            mode == Mode.MANUAL && email != null && account?.aasToken != null -> State(mode, email, account)
            else -> null
        }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        const val ENTRY = "auth"
    }
}
