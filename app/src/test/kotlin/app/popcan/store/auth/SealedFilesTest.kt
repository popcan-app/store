package app.popcan.store.auth

import app.popcan.store.Fuzz
import java.io.File
import java.security.ProviderException
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SealedFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val key = newKey()
    private val secret = "aas_et/secret".encodeToByteArray()

    @Test
    fun valuesAreSealedAndBoundToTheirName() {
        val dir = File(folder.root, "vault")
        val files = SealedFiles(dir) { key }
        assertNull(files.read("auth"))
        files.write("auth", secret)
        assertArrayEquals(secret, files.read("auth"))
        assertFalse("secret" in File(dir, "auth").readBytes().decodeToString())
        val first = File(dir, "auth").readBytes()
        files.write("auth", secret)
        assertFalse(first.contentEquals(File(dir, "auth").readBytes()))
        File(dir, "auth").copyTo(File(dir, "other"))
        assertNull(files.read("other"))
        assertNull(SealedFiles(dir) { newKey() }.read("auth"))
        assertNull(SealedFiles(dir) { throw ProviderException("no keystore") }.read("auth"))
        files.clear()
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun namesCannotLeaveTheFolder() {
        val files = SealedFiles(folder.root) { key }
        for (name in listOf("", "../x", "a/b", ".")) assertThrows(IllegalArgumentException::class.java) { files.read(name) }
    }

    @Test
    fun fuzzDamagedFiles() {
        val files = SealedFiles(folder.root) { key }
        files.write("auth", secret)
        val target = File(folder.root, "auth")
        val good = target.readBytes()
        Fuzz.bytes("sealed", listOf(good)) { input ->
            target.writeBytes(input)
            val read = files.read("auth")
            assertTrue(read == null || input.contentEquals(good))
        }
    }
}
