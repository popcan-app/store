package app.popcan.store.auth

import com.aurora.gplayapi.device.DeviceProfile
import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.session.AnonymousSession
import com.aurora.gplayapi.session.AuthenticatedSession
import com.aurora.gplayapi.session.DefaultPlaySessions
import com.aurora.gplayapi.session.PlaySession
import com.aurora.gplayapi.session.SessionFactory
import com.aurora.gplayapi.session.TokenType
import java.util.Locale

class PlaySessionMaker(
    private val engine: HttpEngine,
    private val device: () -> DeviceProfile,
    private val locale: () -> Locale,
    private val clock: () -> Long,
) : SessionMaker {
    private val factory = SessionFactory(engine)

    override suspend fun anonymous(): AnonymousSession =
        DefaultPlaySessions(engine, device(), locale()).session() as AnonymousSession

    override suspend fun account(email: String, token: String): AuthenticatedSession =
        factory.authenticate(email, token, TokenType.AUTH, device(), locale())

    override suspend fun signedIn(credentials: Credentials): AuthenticatedSession =
        factory.authenticate(credentials.email, credentials.token, TokenType.AAS, device(), locale())

    override fun isCurrent(session: PlaySession): Boolean {
        if (session.locale != locale() || session.device.fingerprint != device().fingerprint) return false
        return session !is AnonymousSession || clock() - session.mintedAtMillis in 0..<ANONYMOUS_LIFETIME_MILLIS
    }

    private companion object {
        const val ANONYMOUS_LIFETIME_MILLIS = 8 * 3_600_000L
    }
}
