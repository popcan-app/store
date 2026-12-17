package app.popcan.store.download

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

class Staging(private val root: File, private val free: (File) -> Long = File::getUsableSpace) {
    fun prepare(id: String, bytes: Long, count: Int): List<File> {
        val dir = dir(id)
        try {
            Files.createDirectories(root.toPath())
            if (Files.isSymbolicLink(root.toPath())) throw IOException("the staging folder is a link")
            if (free(root) - RESERVE_BYTES < bytes) throw StoreException(ErrorCode.STORAGE)
            Files.createDirectory(dir.toPath())
        } catch (_: IOException) {
            throw StoreException(ErrorCode.STORAGE)
        }
        return List(count) { File(dir, "$it.part") }
    }

    fun remove(id: String) = delete(dir(id))

    fun wipe() {
        root.listFiles()?.forEach(::delete)
    }

    private fun dir(id: String): File {
        require(id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' })
        return File(root, id)
    }

    private fun delete(file: File) {
        if (Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.listFiles()?.forEach(::delete)
        file.delete()
    }

    companion object {
        const val RESERVE_BYTES = 256L shl 20
    }
}
