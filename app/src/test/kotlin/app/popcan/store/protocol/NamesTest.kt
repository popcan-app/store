package app.popcan.store.protocol

import app.popcan.store.Fuzz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test
    fun packages() {
        for (good in listOf("com.example", "com.Example_1.app2", "a.b")) assertTrue(good, Names.isPackage(good))
        for (bad in listOf("", "com", "com.", ".com", "com..a", "com.1a", "com.a-b", "com/a.b", "com.a\u0000", "com.а", "a.${"b".repeat(300)}")) {
            assertFalse(bad, Names.isPackage(bad))
        }
    }

    @Test
    fun emails() {
        for (good in listOf("a@example.com", "first.last+tag@example.org")) assertTrue(good, Names.isEmail(good))
        for (bad in listOf("", "a", "@b", "a@", "a@@b", "a b@example.com", "a\n@example.com", "a\"@example.com")) {
            assertFalse(bad, Names.isEmail(bad))
        }
    }

    @Test
    fun textIsCutWithoutBreakingCharacters() {
        assertEquals("a", Text.line("a😀", 2))
        assertEquals("a😀", Text.line("a😀b", 3))
        assertEquals("ab", Text.line("a\u0000\nb", 10))
        assertEquals("a\nb", Text.block("a\u0007\nb", 10))
        assertEquals("�", Text.line("\udc00", 10))
        Fuzz.text("text", listOf("plain", "a😀b", "‮abc\n")) { input ->
            for (max in listOf(0, 1, 5)) {
                val out = Text.line(input, max)
                assertTrue(out.length <= max)
                assertTrue(out.none { it.isISOControl() })
                assertEquals(out, out.encodeToByteArray().decodeToString())
            }
        }
    }

    @Test
    fun responsesStayUnderTheLimit() {
        val large = kotlinx.serialization.json.JsonObject(
            mapOf("a" to kotlinx.serialization.json.JsonPrimitive("a".repeat(Protocol.MAX_RESPONSE_BYTES))),
        )
        assertTrue("\"too_large\"" in ResponseEncoder.result("a", large).decodeToString())
        assertEquals(null, ResponseEncoder.event("download", large))
        assertEquals(
            """{"v":1,"id":null,"error":{"code":"busy","message":"too many calls or downloads at once"}}""",
            ResponseEncoder.error(null, ErrorCode.BUSY).decodeToString(),
        )
    }
}
