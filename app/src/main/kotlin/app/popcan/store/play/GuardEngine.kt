package app.popcan.store.play

import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.net.HttpMethod
import com.aurora.gplayapi.net.HttpResponse
import com.aurora.gplayapi.net.PlayRequest
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

class BlockedRequest : IOException("the store does not send this request")

class GuardEngine(private val engine: HttpEngine, private val open: () -> Boolean) : HttpEngine {
    private val acquiring = AtomicReference<FreeApp?>(null)

    private class FreeApp(val packageName: String, val versionCode: Long)

    suspend fun <T> acquiringFree(packageName: String, versionCode: Long, block: suspend () -> T): T {
        val app = FreeApp(packageName, versionCode)
        check(acquiring.compareAndSet(null, app))
        try {
            return block()
        } finally {
            acquiring.set(null)
        }
    }

    override suspend fun execute(request: PlayRequest): HttpResponse {
        if (!open()) throw BlockedRequest()
        return when (request.method to request.url.substringBefore('?')) {
            in ALWAYS -> engine.execute(request)
            ACQUIRE -> if (acquiring.get() != null) engine.execute(request) else throw BlockedRequest()
            PURCHASE -> if (isFree(request)) engine.execute(request) else HttpResponse(code = 400, body = ByteArray(0))
            else -> throw BlockedRequest()
        }
    }

    private fun isFree(request: PlayRequest): Boolean {
        val app = acquiring.get() ?: return false
        return '?' !in request.url &&
            request.query["doc"] == app.packageName &&
            request.query["vc"] == app.versionCode.toString() &&
            request.query["ot"] == "1"
    }

    private companion object {
        const val ACCOUNT = "https://android.clients.google.com"
        const val DEVICE = "https://play.googleapis.com"
        val ACQUIRE = HttpMethod.POST to "$ACCOUNT/fdfe/acquire"
        val PURCHASE = HttpMethod.POST to "$ACCOUNT/fdfe/purchase"
        val ALWAYS = setOf(
            HttpMethod.POST to "$ACCOUNT/checkin",
            HttpMethod.POST to "$ACCOUNT/auth",
            HttpMethod.POST to "$ACCOUNT/fdfe/uploadDeviceConfig",
            HttpMethod.GET to "$ACCOUNT/fdfe/delivery",
            HttpMethod.POST to "$DEVICE/checkin",
            HttpMethod.POST to "$DEVICE/fdfe/uploadDeviceConfig",
            HttpMethod.POST to "$DEVICE/fdfe/getItems",
            HttpMethod.GET to "$DEVICE/fdfe/delivery",
            HttpMethod.POST to "https://play.google.com/_/PlayStoreUi/data/batchexecute",
        )
    }
}
