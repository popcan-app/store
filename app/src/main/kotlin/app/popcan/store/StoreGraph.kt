package app.popcan.store

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import app.popcan.store.auth.Auth
import app.popcan.store.auth.KeystoreKey
import app.popcan.store.auth.MicrogAccounts
import app.popcan.store.auth.PlaySessionMaker
import app.popcan.store.auth.SealedFiles
import app.popcan.store.auth.SignInActivity
import app.popcan.store.auth.SignInFlow
import app.popcan.store.auth.TokenExchange
import app.popcan.store.download.Downloads
import app.popcan.store.download.Fetcher
import app.popcan.store.download.Staging
import app.popcan.store.play.GuardEngine
import app.popcan.store.play.Http
import app.popcan.store.play.PlayCatalog
import com.aurora.gplayapi.android.NativeDeviceProperties
import com.aurora.gplayapi.device.DeviceProfile
import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.engine.OkHttpEngine
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class StoreGraph private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = Http.client()
    private val api = Http.api(client)
    private val engine: GuardEngine = GuardEngine(OkHttpEngine(api)) { auth.mayUseNetwork() }
    private val device: DeviceProfile by lazy {
        DeviceRegistry.parse("native", NativeDeviceProperties.read(context))
    }
    private val exchange = TokenExchange(engine, ::locale)

    val signIn = SignInFlow(SystemClock::elapsedRealtime)

    private val downloads = Downloads(
        scope = scope,
        staging = Staging(File(context.noBackupFilesDir, "staging")),
        fetcher = Fetcher(client) { Thread.sleep(1000L shl it) },
        clock = SystemClock::elapsedRealtime,
    )

    private val auth: Auth<PendingIntent> = Auth(
        vault = SealedFiles(File(context.noBackupFilesDir, "vault"), KeystoreKey::get),
        accounts = MicrogAccounts(context),
        maker = PlaySessionMaker(engine, { device }, ::locale, System::currentTimeMillis),
        flow = signIn,
        onSwitch = ::switched,
    )

    val dispatcher = Dispatcher(
        auth = auth,
        catalog = PlayCatalog(engine, auth, Build.SUPPORTED_ABIS.toList(), ::locale),
        downloads = downloads,
        versionCode = BuildConfig.VERSION_CODE,
        versionName = BuildConfig.VERSION_NAME,
        signIn = ::signInScreen,
    )

    fun exchange(ticket: String, token: String) {
        scope.launch { auth.completeSignIn(ticket) { exchange.exchange(token) } }
    }

    fun close() {
        signIn.cancel()
        downloads.close()
    }

    private fun switched() {
        api.dispatcher.cancelAll()
        downloads.cancelUnfinished()
    }

    private fun signInScreen(ticket: String): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, SignInActivity::class.java)
            .putExtra(SignInActivity.EXTRA_TICKET, ticket)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT,
    )

    private fun locale(): Locale {
        val locale = Locale.getDefault()
        return if (locale.country.isEmpty()) Locale.of(locale.language.ifEmpty { "en" }, "US") else locale
    }

    companion object {
        @SuppressLint("StaticFieldLeak")
        private var instance: StoreGraph? = null

        @Synchronized
        fun get(context: Context): StoreGraph =
            instance ?: StoreGraph(context.applicationContext).also { instance = it }
    }
}
