package app.popcan.store.play

import app.popcan.store.Fuzz
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryPlanTest {
    private val name = "com.example.one"
    private val abis = listOf("arm64-v8a")

    private fun file(
        name: String = "base.apk",
        kind: FileKind = FileKind.BASE,
        size: Long = 10,
        sha256: String = "a".repeat(64),
        sha1: String = "b".repeat(40),
        url: String = "https://play.googleapis.com/download/x",
    ) = OfferedFile(name, kind, url, size, sha256, sha1)

    private fun refused(code: ErrorCode, vararg files: OfferedFile) {
        val e = assertThrows(StoreException::class.java) { DeliveryPlan.of(name, abis, files.toList()) }
        assertEquals(code, e.code)
    }

    @Test
    fun keepsTheBaseAndFittingSplitsAndObb() {
        val plan = DeliveryPlan.of(
            name,
            abis,
            listOf(
                file("config.x86_64.apk", FileKind.SPLIT),
                file("main.7.$name.obb", FileKind.OBB, sha256 = "", size = 5),
                file("config.arm64_v8a.apk", FileKind.SPLIT),
                file("maps.config.armeabi_v7a.apk", FileKind.SPLIT),
                file("config.xxhdpi.apk", FileKind.SPLIT),
                file(),
            ),
        )
        assertEquals(listOf("base.apk", "config.arm64_v8a.apk", "config.xxhdpi.apk", "main.7.$name.obb"), plan.files.map { it.name })
        assertEquals(35, plan.total)
        assertEquals(listOf("SHA-256", "SHA-256", "SHA-256", "SHA-1"), plan.files.map { it.hash.algorithm })
    }

    @Test
    fun refusesHostileNames() {
        for (bad in listOf("../x.apk", "a/b.apk", ".x.apk", "x.obb", "a..b.apk", "base.apk", "${"a".repeat(201)}.apk", ".apk", "a\u0000.apk")) {
            refused(ErrorCode.UPSTREAM, file(), file(bad, FileKind.SPLIT))
        }
        for (bad in listOf("main.7.com.example.two.obb", "main.x.$name.obb", "../main.7.$name.obb", "main..$name.obb", "other.7.$name.obb")) {
            refused(ErrorCode.UPSTREAM, file(), file(bad, FileKind.OBB))
        }
        refused(ErrorCode.UPSTREAM, file("other.apk"))
        refused(ErrorCode.UPSTREAM, file(), file("A.apk", FileKind.SPLIT), file("a.apk", FileKind.SPLIT))
    }

    @Test
    fun refusesMissingHashesBasesAndSizes() {
        refused(ErrorCode.NOT_FOUND)
        refused(ErrorCode.INTEGRITY, file(sha256 = ""))
        refused(ErrorCode.INTEGRITY, file(sha256 = "A".repeat(64)))
        refused(ErrorCode.INTEGRITY, file(), file("main.1.$name.obb", FileKind.OBB, sha256 = "", sha1 = ""))
        refused(ErrorCode.UPSTREAM, file("config.en.apk", FileKind.SPLIT))
        refused(ErrorCode.UPSTREAM, file(), file())
        refused(ErrorCode.UPSTREAM, file(size = 0))
        refused(ErrorCode.UPSTREAM, file(size = -1))
        refused(ErrorCode.TOO_LARGE, file(size = DeliveryPlan.MAX_FILE_BYTES + 1))
        refused(
            ErrorCode.TOO_LARGE,
            file(size = DeliveryPlan.MAX_FILE_BYTES),
            file("a.apk", FileKind.SPLIT, size = DeliveryPlan.MAX_FILE_BYTES),
            file("b.apk", FileKind.SPLIT),
        )
        refused(ErrorCode.TOO_LARGE, *Array(DeliveryPlan.MAX_FILES + 1) { file("s$it.apk", FileKind.SPLIT) })
    }

    @Test
    fun refusesForeignUrls() {
        val bad = listOf(
            "http://play.googleapis.com/x", "https://example.com/x", "https://googleapis.com.example.com/x",
            "https://notgoogle.com/x", "https://play.googleapis.com:8443/x", "https://a@play.googleapis.com/x",
            "https://example.com\\@google.com/", "file:///data/x", "", "https://127.0.0.1/", "https://google.com#x",
        )
        for (url in bad) {
            assertFalse(url, DownloadUrls.isAllowed(url))
            refused(ErrorCode.UPSTREAM, file(url = url))
        }
        for (url in listOf("https://play.googleapis.com/a?b=c", "https://r1---sn-x.gvt1.com/edgedl/a")) {
            assertTrue(url, DownloadUrls.isAllowed(url))
        }
    }

    @Test
    fun fuzz() {
        Fuzz.text("names", listOf("config.arm64_v8a.apk", "main.7.$name.obb", "a..b.apk")) { input ->
            for (kind in FileKind.entries) {
                try {
                    val plan = DeliveryPlan.of(name, abis, listOf(file(), file(input, kind)))
                    for (planned in plan.files) {
                        assertTrue(planned.name.none { it == '/' || it == '\\' || it.isISOControl() })
                        assertFalse(planned.name.startsWith("."))
                        assertFalse(".." in planned.name)
                    }
                } catch (_: StoreException) {
                    continue
                }
            }
        }
        Fuzz.text("urls", listOf("https://play.googleapis.com/download/a?b=c", "https://x.gvt1.com/a")) { input ->
            if (DownloadUrls.isAllowed(input)) {
                val host = okhttp3.HttpUrl.Builder().scheme("https").host("example.com").build().resolve(input)?.host
                if (host != null) assertTrue(input, listOf("googleapis.com", "google.com", "googleusercontent.com", "gvt1.com", "gvt1-cn.com", "ggpht.com").any { host == it || host.endsWith(".$it") })
            }
        }
    }
}
