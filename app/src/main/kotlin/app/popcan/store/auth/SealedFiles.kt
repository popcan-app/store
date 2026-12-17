package app.popcan.store.auth

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface Vault {
    fun read(name: String): ByteArray?

    fun write(name: String, value: ByteArray)

    fun clear()
}

class SealedFiles(private val dir: File, private val key: () -> SecretKey) : Vault {
    @Synchronized
    override fun read(name: String): ByteArray? {
        val file = file(name)
        if (!file.isFile || file.length() !in (1L + IV_BYTES + TAG_BYTES)..MAX_FILE_BYTES) return null
        return try {
            val sealed = file.readBytes()
            if (sealed[0] != FORMAT) return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BYTES * 8, sealed, 1, IV_BYTES))
            cipher.updateAAD(associated(name))
            cipher.doFinal(sealed, 1 + IV_BYTES, sealed.size - 1 - IV_BYTES)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    override fun write(name: String, value: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == IV_BYTES)
        cipher.updateAAD(associated(name))
        val sealed = byteArrayOf(FORMAT) + cipher.iv + cipher.doFinal(value)
        if (sealed.size > MAX_FILE_BYTES) throw IOException("the value is too large")
        dir.mkdirs()
        val target = file(name)
        val temporary = File(dir, "$name.tmp")
        try {
            FileOutputStream(temporary).use {
                it.write(sealed)
                it.fd.sync()
            }
            if (!temporary.renameTo(target)) throw IOException("the value cannot be stored")
        } finally {
            temporary.delete()
        }
    }

    @Synchronized
    override fun clear() {
        dir.listFiles()?.forEach { it.delete() }
        if (!dir.listFiles().isNullOrEmpty()) throw IOException("the values cannot be removed")
    }

    private fun file(name: String): File {
        require(name.isNotEmpty() && name.all { it in 'a'..'z' })
        return File(dir, name)
    }

    private fun associated(name: String) = "app.popcan.store/$FORMAT/$name".encodeToByteArray()

    private companion object {
        const val FORMAT: Byte = 1
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val MAX_FILE_BYTES = 1L shl 20
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
