package app.popcan.store

import app.popcan.store.protocol.Call
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Mode
import app.popcan.store.protocol.Protocol
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceTest {
    private val sources = File(System.getProperty("store.root"), "app/src/main/kotlin").walk().filter { it.extension == "kt" }.toList()

    @Test
    fun nothingIsLogged() {
        assertFalse(sources.isEmpty())
        val logging = Regex("""\bLog\.|\bprintln\(|printStackTrace|AndroidLogger|\bSlog\b|System\.(out|err)""")
        assertEquals(emptyList<String>(), sources.filter { logging.containsMatchIn(it.readText()) }.map { it.name })
    }

    @Test
    fun pagesGetNoBridge() {
        val bridge = Regex("addJavascriptInterface|evaluateJavascript|addWebMessageListener|createWebMessageChannel|postWebMessage|javascript:")
        assertEquals(emptyList<String>(), sources.filter { bridge.containsMatchIn(it.readText()) }.map { it.name })
    }

    @Test
    fun noTokenDispenserIsKnown() {
        val text = sources.joinToString("\n") { it.readText() }
        assertFalse(Regex("dispens|auroraoss\\.com", RegexOption.IGNORE_CASE).containsMatchIn(text))
    }

    @Test
    fun theProtocolDocumentNamesEveryMethodErrorAndCap() {
        val document = File(System.getProperty("store.root"), "docs/PROTOCOL.md").readText()
        val names = Call.METHODS + ErrorCode.entries.map { it.wire } + Mode.entries.map { it.wire } + listOf(
            Protocol.DESCRIPTOR, Protocol.EVENTS_DESCRIPTOR,
        )
        assertEquals(emptyList<String>(), names.filter { "`$it`" !in document && "### $it" !in document && ", $it" !in document })
        val keys = listOf(
            "downloads", "downloadCount", "ads", "inAppPurchases", "ageRating", "stars", "contact", "privacyPolicy", "permissions", "dataSafety",
        )
        assertEquals(emptyList<String>(), keys.filter { "| `$it`" !in document && "`, `$it`" !in document })
        val numbers = listOf(
            "65 536" to Protocol.MAX_REQUEST_BYTES, "524 288" to Protocol.MAX_RESPONSE_BYTES, "4096" to Protocol.MAX_EVENT_BYTES,
            "4096" to Protocol.MAX_PAGE_TOKEN, "223" to Protocol.MAX_PACKAGE, "200" to Protocol.MAX_QUERY, "254" to Protocol.MAX_EMAIL,
        )
        for ((text, value) in numbers) {
            assertEquals(value, text.replace(" ", "").toInt())
            assertTrue(text, text in document)
        }
    }
}
