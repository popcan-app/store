package app.popcan.store.auth

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Names
import app.popcan.store.protocol.StoreException
import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.net.HttpMethod
import com.aurora.gplayapi.net.PlayRequest
import com.aurora.gplayapi.net.RequestBody
import java.util.Locale

class Credentials(val email: String, val token: String)

class TokenExchange(private val engine: HttpEngine, private val locale: () -> Locale) {
    suspend fun exchange(oauthToken: String): Credentials {
        val locale = locale()
        val response = engine.execute(
            PlayRequest(
                method = HttpMethod.POST,
                url = "https://android.clients.google.com/auth",
                headers = mapOf("app" to "com.google.android.gms", "User-Agent" to ""),
                body = RequestBody.Form(
                    mapOf(
                        "lang" to locale.toLanguageTag(),
                        "google_play_services_version" to "19629032",
                        "sdk_version" to "28",
                        "device_country" to locale.country.lowercase(Locale.ROOT),
                        "service" to "ac2dm",
                        "get_accountid" to "1",
                        "ACCESS_TOKEN" to "1",
                        "callerPkg" to "com.google.android.gms",
                        "add_account" to "1",
                        "Token" to oauthToken,
                        "callerSig" to "38918a453d07199354f8b19af05ec6562ced5788",
                        "droidguard_results" to "null",
                    ),
                ),
            ),
        )
        if (response.code == 429) throw StoreException(ErrorCode.RATE_LIMITED)
        if (response.code in 500..599) throw StoreException(ErrorCode.UPSTREAM)
        if (!response.isSuccessful) throw StoreException(ErrorCode.SIGN_IN_FAILED)
        return parse(response.body) ?: throw StoreException(ErrorCode.SIGN_IN_FAILED)
    }

    companion object {
        private const val MAX_BYTES = 64 * 1024
        private const val MAX_TOKEN = 4096

        fun parse(body: ByteArray): Credentials? {
            if (body.size > MAX_BYTES) return null
            var email: String? = null
            var token: String? = null
            for (line in body.decodeToString().lineSequence()) {
                val value = line.substringAfter('=', "").trimEnd('\r')
                when (line.substringBefore('=')) {
                    "Email" -> if (email == null) email = value else return null
                    "Token" -> if (token == null) token = value else return null
                }
            }
            val name = email?.takeIf(Names::isEmail) ?: return null
            val secret = token?.takeIf { it.length in 1..MAX_TOKEN && it.all { c -> c in '!'..'~' } } ?: return null
            return Credentials(name, secret)
        }
    }
}
