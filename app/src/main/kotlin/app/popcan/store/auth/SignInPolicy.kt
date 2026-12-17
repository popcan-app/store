package app.popcan.store.auth

import java.net.URI
import java.net.URISyntaxException

object SignInPolicy {
    const val START = "https://accounts.google.com/EmbeddedSetup"
    const val HOST = "accounts.google.com"
    private const val COOKIE = "oauth_token"
    private const val MAX_COOKIES = 64 * 1024
    private const val MAX_TOKEN = 4096
    private const val MAX_URL = 64 * 1024
    private val RESOURCE_HOSTS = setOf(HOST, "www.google.com", "apis.google.com", "fonts.googleapis.com")
    private val RESOURCE_DOMAINS = listOf(".gstatic.com", ".googleusercontent.com")

    fun isPage(url: String): Boolean = host(url) == HOST

    fun isResource(url: String): Boolean {
        val host = host(url) ?: return false
        return host in RESOURCE_HOSTS || RESOURCE_DOMAINS.any { host.endsWith(it) }
    }

    fun token(cookies: String?): String? {
        if (cookies == null || cookies.length > MAX_COOKIES) return null
        val value = cookies.splitToSequence(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE=") }
            ?.substring(COOKIE.length + 1)
            ?: return null
        return value.takeIf { it.length in 1..MAX_TOKEN && it.all { c -> c in '!'..'~' && c != '"' && c != ',' && c != '\\' } }
    }

    private fun host(url: String): String? {
        if (url.length > MAX_URL) return null
        val end = url.indexOfFirst { it == '?' || it == '#' }
        val uri = try {
            URI(if (end < 0) url else url.substring(0, end))
        } catch (_: URISyntaxException) {
            return null
        }
        if (uri.scheme?.lowercase() != "https" || uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri.host?.lowercase()
    }
}
