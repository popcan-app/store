package app.popcan.store.play

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import java.net.URI
import java.net.URISyntaxException

object DownloadUrls {
    private const val MAX_URL = 8192
    private val DOMAINS = listOf("googleapis.com", "google.com", "googleusercontent.com", "gvt1.com", "gvt1-cn.com", "ggpht.com")

    fun isAllowed(url: String): Boolean {
        if (url.length > MAX_URL) return false
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawFragment != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        return isGoogleHost(uri.host ?: return false, DOMAINS)
    }

    fun require(url: String): String = if (isAllowed(url)) url else throw StoreException(ErrorCode.UPSTREAM)

    fun isImage(url: String): Boolean {
        if (url.length > StoreApp.MAX_URL) return false
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        return uri.scheme == "https" && uri.rawUserInfo == null && uri.port == -1 &&
            isGoogleHost(uri.host ?: return false, listOf("googleusercontent.com", "ggpht.com"))
    }

    fun link(value: String): String {
        val url = value.trim()
        if (url.length > StoreApp.MAX_URL || url.any { it !in '!'..'~' }) return ""
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return ""
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http" || uri.rawUserInfo != null || '.' !in uri.host.orEmpty()) return ""
        return scheme + url.substring(scheme.length)
    }

    private fun isGoogleHost(host: String, domains: List<String>): Boolean {
        val name = host.lowercase()
        return domains.any { name == it || name.endsWith(".$it") }
    }
}
