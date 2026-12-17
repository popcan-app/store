package app.popcan.store

import app.popcan.store.auth.Auth
import app.popcan.store.auth.Selection
import app.popcan.store.download.DownloadListener
import app.popcan.store.download.Downloads
import app.popcan.store.play.Catalog
import app.popcan.store.protocol.Call
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.RequestDecoder
import app.popcan.store.protocol.RequestException
import app.popcan.store.protocol.ResponseEncoder
import app.popcan.store.protocol.StoreException
import java.io.File
import java.util.concurrent.Semaphore
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class Reply<C>(val body: ByteArray, val screen: C? = null, val file: File? = null)

class Dispatcher<C : Any>(
    private val auth: Auth<C>,
    private val catalog: Catalog,
    private val downloads: Downloads,
    private val versionCode: Int,
    private val versionName: String,
    private val signIn: (String) -> C,
) {
    private val slots = Semaphore(Protocol.MAX_CALLS)

    private class Outcome<C>(val result: JsonObject, val screen: C? = null, val file: File? = null)

    suspend fun handle(bytes: ByteArray, listener: DownloadListener): Reply<C> {
        val request = try {
            RequestDecoder.decode(bytes)
        } catch (e: RequestException) {
            return Reply(ResponseEncoder.error(e.id, e.code))
        }
        return try {
            val outcome = run(request.call, listener)
            Reply(ResponseEncoder.result(request.id, outcome.result), outcome.screen, outcome.file)
        } catch (e: StoreException) {
            Reply(ResponseEncoder.error(request.id, e.code))
        } catch (_: TimeoutCancellationException) {
            Reply(ResponseEncoder.error(request.id, ErrorCode.TIMEOUT))
        } catch (_: Exception) {
            Reply(ResponseEncoder.error(request.id, ErrorCode.INTERNAL))
        }
    }

    private suspend fun run(call: Call, listener: DownloadListener): Outcome<C> = when (call) {
        Call.Hello -> Outcome(hello())
        Call.AuthStatus -> Outcome(auth.status())
        is Call.AuthSelect -> {
            val selection = if (call.mode.wire == "none") {
                auth.select(call.mode, null, false)
            } else {
                limited { auth.select(call.mode, call.account, call.signIn) }
            }
            when (selection) {
                Selection.Selected -> Outcome(selected(null))
                is Selection.Consent -> Outcome(selected("consent"), selection.screen)
                is Selection.SignIn -> Outcome(selected("sign_in"), signIn(selection.ticket))
            }
        }
        is Call.Search -> limited {
            val page = catalog.search(call.query, call.page)
            Outcome(
                buildJsonObject {
                    put("apps", JsonArray(page.apps.map { it.card() }))
                    put("next", page.next?.let(::JsonPrimitive) ?: JsonNull)
                },
            )
        }
        is Call.Details -> limited {
            val apps = catalog.details(call.packages).associateBy { it.packageName }
            Outcome(
                buildJsonObject {
                    put("apps", JsonArray(call.packages.mapNotNull { apps[it]?.details(full = call.packages.size == 1) }))
                    put("missing", JsonArray(call.packages.filter { it !in apps }.map(::JsonPrimitive)))
                },
            )
        }
        is Call.Reviews -> limited {
            val page = catalog.reviews(call.packageName, call.sort, call.page)
            Outcome(
                buildJsonObject {
                    put("reviews", JsonArray(page.reviews.map { it.json() }))
                    put("next", page.next?.let(::JsonPrimitive) ?: JsonNull)
                },
            )
        }
        is Call.Download -> {
            if (!auth.mayUseNetwork()) throw StoreException(ErrorCode.MODE_REQUIRED)
            Outcome(
                downloads.start(call.packageName, call.versionCode, listener) {
                    catalog.delivery(call.packageName, call.versionCode, call.installedCertSha1)
                },
            )
        }
        is Call.DownloadStatus -> Outcome(downloads.status(call.download))
        is Call.DownloadCancel -> Outcome(downloads.cancel(call.download))
        is Call.DownloadOpen -> {
            val file = downloads.open(call.download, call.file)
            Outcome(JsonObject(mapOf("size" to JsonPrimitive(file.length()))), file = file)
        }
        is Call.DownloadRelease -> {
            downloads.release(call.download)
            Outcome(JsonObject(emptyMap()))
        }
    }

    private suspend fun <T> limited(block: suspend () -> T): T {
        if (!slots.tryAcquire()) throw StoreException(ErrorCode.BUSY)
        try {
            return withTimeout(Protocol.CALL_TIMEOUT_MILLIS) { block() }
        } finally {
            slots.release()
        }
    }

    private fun selected(action: String?): JsonObject = buildJsonObject {
        put("action", action?.let(::JsonPrimitive) ?: JsonNull)
        put("status", auth.status())
    }

    private fun hello(): JsonObject = buildJsonObject {
        put("protocol", JsonPrimitive(Protocol.VERSION))
        put("versionCode", JsonPrimitive(versionCode))
        put("versionName", JsonPrimitive(versionName))
        put("methods", JsonArray(Call.METHODS.map(::JsonPrimitive)))
        put(
            "limits",
            buildJsonObject {
                put("calls", JsonPrimitive(Protocol.MAX_CALLS))
                put("packages", JsonPrimitive(Protocol.MAX_PACKAGES))
                put("downloads", JsonPrimitive(Downloads.MAX_DOWNLOADS))
            },
        )
    }
}
