package app.popcan.store.play

import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException

enum class FileKind(val wire: String) {
    BASE("base"),
    SPLIT("split"),
    OBB("obb"),
}

class OfferedFile(
    val name: String,
    val kind: FileKind,
    val url: String,
    val size: Long,
    val sha256: String,
    val sha1: String,
)

class PlannedFile(val name: String, val kind: FileKind, val url: String, val size: Long, val hash: FileHash)

class FileHash(val algorithm: String, val hex: String)

class DeliveryPlan private constructor(val files: List<PlannedFile>) {
    val total: Long = files.sumOf { it.size }

    companion object {
        const val MAX_FILES = 128
        const val MAX_FILE_BYTES = 4L shl 30
        const val MAX_TOTAL_BYTES = 8L shl 30

        private val ABI_SPLITS = mapOf(
            "armeabi" to "armeabi",
            "armeabi_v7a" to "armeabi-v7a",
            "arm64_v8a" to "arm64-v8a",
            "x86" to "x86",
            "x86_64" to "x86_64",
            "riscv64" to "riscv64",
        )

        fun of(packageName: String, abis: List<String>, offered: List<OfferedFile>): DeliveryPlan {
            if (offered.isEmpty()) throw StoreException(ErrorCode.NOT_FOUND)
            if (offered.size > MAX_FILES) throw StoreException(ErrorCode.TOO_LARGE)
            val files = offered.filter { fits(it, abis) }.map { planned(packageName, it) }
            if (files.count { it.kind == FileKind.BASE } != 1) throw StoreException(ErrorCode.UPSTREAM)
            if (files.map { it.name.lowercase() }.toSet().size != files.size) throw StoreException(ErrorCode.UPSTREAM)
            var total = 0L
            for (file in files) {
                if (file.size > MAX_FILE_BYTES) throw StoreException(ErrorCode.TOO_LARGE)
                total += file.size
                if (total > MAX_TOTAL_BYTES) throw StoreException(ErrorCode.TOO_LARGE)
            }
            return DeliveryPlan(files.sortedBy { it.kind.ordinal })
        }

        private fun fits(file: OfferedFile, abis: List<String>): Boolean {
            if (file.kind != FileKind.SPLIT) return true
            val config = file.name.removeSuffix(".apk").substringAfterLast("config.", "")
            val abi = ABI_SPLITS[config] ?: return true
            return abi in abis
        }

        private fun planned(packageName: String, file: OfferedFile): PlannedFile {
            val named = when (file.kind) {
                FileKind.BASE -> file.name == "base.apk"
                FileKind.SPLIT -> isSplitName(file.name)
                FileKind.OBB -> isObbName(file.name, packageName)
            }
            if (!named || file.size <= 0) throw StoreException(ErrorCode.UPSTREAM)
            val hash = when {
                isHash(file.sha256, 64) -> FileHash("SHA-256", file.sha256)
                file.kind == FileKind.OBB && isHash(file.sha1, 40) -> FileHash("SHA-1", file.sha1)
                else -> throw StoreException(ErrorCode.INTEGRITY)
            }
            return PlannedFile(file.name, file.kind, DownloadUrls.require(file.url), file.size, hash)
        }

        private fun isHash(value: String, length: Int) =
            value.length == length && value.all { it in '0'..'9' || it in 'a'..'f' }

        internal fun isSplitName(name: String): Boolean {
            val stem = name.removeSuffix(".apk")
            return stem.length != name.length &&
                stem.length in 1..200 &&
                stem != "base" &&
                stem.first() != '.' &&
                stem.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" } &&
                ".." !in name
        }

        internal fun isObbName(name: String, packageName: String): Boolean {
            val rest = when {
                name.startsWith("main.") -> name.removePrefix("main.")
                name.startsWith("patch.") -> name.removePrefix("patch.")
                else -> return false
            }
            val version = rest.substringBefore('.')
            return version.length in 1..19 && version.all { it in '0'..'9' } && rest == "$version.$packageName.obb"
        }
    }
}
