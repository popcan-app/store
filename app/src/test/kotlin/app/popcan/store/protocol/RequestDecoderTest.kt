package app.popcan.store.protocol

import app.popcan.store.Fuzz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestDecoderTest {
    private val download = "0123456789abcdef0123456789abcdef"

    private fun decode(json: String) = RequestDecoder.decode(json.encodeToByteArray())

    private fun call(method: String, params: String) = decode("""{"v":1,"id":"a-1","method":"$method","params":$params}""").call

    private fun refused(json: String) = assertThrows(RequestException::class.java) { decode(json) }

    private fun refusedParams(method: String, params: String) {
        val e = assertThrows("$method $params", RequestException::class.java) { call(method, params) }
        assertEquals("$method $params", ErrorCode.INVALID_REQUEST, e.code)
        assertEquals("a-1", e.id)
    }

    @Test
    fun readsEveryMethod() {
        val samples = mapOf(
            "hello" to ("{}" to Call.Hello),
            "auth.status" to ("{}" to Call.AuthStatus),
            "auth.select" to ("""{"mode":"microg","account":"owner@example.com"}""" to Call.AuthSelect(Mode.MICROG, "owner@example.com", false)),
            "search" to ("""{"query":"notes @ home","page":"abc=_-"}""" to Call.Search("notes @ home", "abc=_-")),
            "details" to ("""{"packages":["com.example.one","com.example.two","com.example.one"]}""" to Call.Details(listOf("com.example.one", "com.example.two"))),
            "reviews" to ("""{"package":"com.example.one","sort":"newest","page":"abc"}""" to Call.Reviews("com.example.one", ReviewSort.NEWEST, "abc")),
            "download" to ("""{"package":"com.example.one","versionCode":12,"installedCertSha1":"${"ab".repeat(20)}"}""" to Call.Download("com.example.one", 12, "ab".repeat(20))),
            "download.status" to ("""{"download":"$download"}""" to Call.DownloadStatus(download)),
            "download.cancel" to ("""{"download":"$download"}""" to Call.DownloadCancel(download)),
            "download.open" to ("""{"download":"$download","file":2}""" to Call.DownloadOpen(download, 2)),
            "download.release" to ("""{"download":"$download"}""" to Call.DownloadRelease(download)),
        )
        assertEquals(Call.METHODS.toSet(), samples.keys)
        for ((method, sample) in samples) assertEquals(sample.second, call(method, sample.first))
        assertEquals(Call.Hello, decode("""{"v":1,"id":"x","method":"hello"}""").call)
        assertEquals(Call.Reviews("com.example.one", ReviewSort.HELPFUL, null), call("reviews", """{"package":"com.example.one"}"""))
        assertEquals(Call.AuthSelect(Mode.MANUAL, null, true), call("auth.select", """{"mode":"manual","signIn":true}"""))
    }

    @Test
    fun refusesBrokenEnvelopes() {
        val broken = listOf(
            "", "null", "[]", "1", "{", """{"v":1}""", """{"v":1,"id":"","method":"hello"}""",
            """{"v":1,"id":"a b","method":"hello"}""", """{"v":1,"id":7,"method":"hello"}""",
            """{"v":1,"id":"${"a".repeat(65)}","method":"hello"}""",
        )
        for (json in broken) assertNull(json, refused(json).id)
        assertEquals(ErrorCode.UNSUPPORTED_VERSION, refused("""{"v":2,"id":"a","method":"hello"}""").code)
        assertEquals(ErrorCode.UNSUPPORTED_VERSION, refused("""{"v":"1","id":"a","method":"hello"}""").code)
        assertEquals(ErrorCode.UNKNOWN_METHOD, refused("""{"v":1,"id":"a","method":"buy"}""").code)
        assertEquals(ErrorCode.INVALID_REQUEST, refused("""{"v":1,"id":"a","method":"hello","params":[]}""").code)
        assertEquals(ErrorCode.INVALID_REQUEST, refused("""{"v":1,"id":"a","method":"hello","extra":1}""").code)
    }

    @Test
    fun refusesParametersOverTheirCaps() {
        refusedParams("hello", """{"a":1}""")
        refusedParams("auth.select", """{"mode":"root"}""")
        refusedParams("auth.select", """{"mode":"none","account":"owner@example.com"}""")
        refusedParams("auth.select", """{"mode":"microg","signIn":true}""")
        refusedParams("auth.select", """{"mode":"manual","signIn":"true"}""")
        refusedParams("auth.select", """{"mode":"microg","account":"${"a".repeat(250)}@example.com"}""")
        refusedParams("auth.select", """{"mode":"microg","account":null}""")
        refusedParams("search", """{"query":""}""")
        refusedParams("search", """{"query":"   "}""")
        refusedParams("search", """{"query":"${"a".repeat(201)}"}""")
        refusedParams("search", """{"query":"a\u0000b"}""")
        refusedParams("search", """{"query":"\ud800"}""")
        refusedParams("search", """{"query":"a","page":"${"a".repeat(4097)}"}""")
        refusedParams("search", """{"query":"a","page":"a\"]"}""")
        refusedParams("details", """{"packages":[]}""")
        refusedParams("details", """{"packages":[${List(51) { "\"com.example.a$it\"" }.joinToString(",")}]}""")
        refusedParams("details", """{"packages":["com.example.one",1]}""")
        refusedParams("reviews", "{}")
        refusedParams("reviews", """{"package":"example"}""")
        refusedParams("reviews", """{"package":"com.example.one","sort":"1"}""")
        refusedParams("reviews", """{"package":"com.example.one","sort":null}""")
        refusedParams("reviews", """{"package":"com.example.one","page":"a\"]"}""")
        refusedParams("reviews", """{"package":"com.example.one","page":"${"a".repeat(4097)}"}""")
        refusedParams("reviews", """{"package":"com.example.one","count":1000}""")
        refusedParams("download", """{"package":"com.example.one"}""")
        refusedParams("download", """{"package":"com.example.one","versionCode":0}""")
        refusedParams("download", """{"package":"com.example.one","versionCode":-1}""")
        refusedParams("download", """{"package":"com.example.one","versionCode":1.5}""")
        refusedParams("download", """{"package":"com.example.one","versionCode":"1"}""")
        refusedParams("download", """{"package":"com.example.one","versionCode":99999999999999999999}""")
        refusedParams("download", """{"package":"com.example.one","versionCode":1,"installedCertSha1":"AB"}""")
        refusedParams("download.open", """{"download":"$download","file":-1}""")
        refusedParams("download.open", """{"download":"$download","file":1024}""")
    }

    @Test
    fun callerCannotNameAPath() {
        for (path in listOf("../../x", "/data/local/tmp", "$download/..", download.uppercase(), "..", "")) {
            refusedParams("download.status", """{"download":"$path"}""")
            refusedParams("download.release", """{"download":"$path"}""")
        }
        refusedParams("download", """{"package":"com.example.one","versionCode":1,"destDir":"/data/local/tmp"}""")
        refusedParams("download", """{"package":"../../etc","versionCode":1}""")
    }

    @Test
    fun refusesOversizedDeepAndMalformedText() {
        refused("""{"v":1,"id":"a","method":"hello","params":{"x":"${"a".repeat(Protocol.MAX_REQUEST_BYTES)}"}}""")
        refused("[".repeat(60_000))
        refused("""{"v":1,"id":"a","method":"hello","params":${"{\"a\":".repeat(9)}1${"}".repeat(9)}}""")
        assertThrows(RequestException::class.java) {
            RequestDecoder.decode("""{"v":1,"id":"a","method":"hello"}""".encodeToByteArray() + byteArrayOf(-1))
        }
    }

    @Test
    fun fuzz() {
        val seeds = Call.METHODS.map {
            """{"v":1,"id":"a-1","method":"$it","params":{"mode":"manual","account":"owner@example.com","signIn":true,"query":"notes","page":"abc","packages":["com.example.one"],"package":"com.example.one","versionCode":12,"download":"$download","file":1}}"""
        } + listOf(
            """{"v":1,"id":"a","method":"search","params":{"query":"notes"}}""",
            """{"v":1,"id":"a","method":"details","params":{"packages":["com.example.one"]}}""",
            """{"v":1,"id":"a","method":"reviews","params":{"package":"com.example.one","sort":"newest","page":"abc"}}""",
            """{"v":1,"id":"a","method":"download","params":{"package":"com.example.one","versionCode":12}}""",
        )
        Fuzz.bytes("request", seeds.map { it.encodeToByteArray() }) { input ->
            try {
                val request = RequestDecoder.decode(input)
                assertTrue(Names.isId(request.id))
                when (val call = request.call) {
                    is Call.Details -> assertTrue(call.packages.size in 1..50 && call.packages.all(Names::isPackage))
                    is Call.Download -> assertTrue(Names.isPackage(call.packageName) && call.versionCode > 0)
                    is Call.Reviews -> assertTrue(Names.isPackage(call.packageName) && call.page?.let(Names::isPageToken) != false)
                    is Call.Search -> assertTrue(Names.isQuery(call.query))
                    is Call.AuthSelect -> assertTrue(call.account == null || Names.isEmail(call.account))
                    else -> Unit
                }
            } catch (_: RequestException) {
                return@bytes
            }
        }
    }
}
