package app.popcan.store.auth

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AuthenticatorException
import android.accounts.OperationCanceledException
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.StoreException
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

class MicrogAccounts(private val context: Context) : DeviceAccounts<PendingIntent> {
    private val manager = AccountManager.get(context)

    override fun emails(): List<String> = manager.getAccountsByType(TYPE).map { it.name }

    override suspend fun token(email: String, rejected: String?): TokenAnswer<PendingIntent> {
        if (rejected != null) manager.invalidateAuthToken(TYPE, rejected)
        val options = Bundle().apply {
            putString("overridePackage", "com.android.vending")
            putByteArray("overrideCertificate", PLAY_CERTIFICATE)
        }
        val result = try {
            runInterruptible(Dispatchers.IO) {
                manager.getAuthToken(Account(email, TYPE), SCOPE, options, false, null, null)
                    .getResult(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
        } catch (_: OperationCanceledException) {
            throw StoreException(ErrorCode.TIMEOUT)
        } catch (_: AuthenticatorException) {
            throw StoreException(ErrorCode.UPSTREAM)
        } catch (_: IOException) {
            throw StoreException(ErrorCode.NETWORK)
        }
        result.getString(AccountManager.KEY_AUTHTOKEN)?.takeIf { it.isNotEmpty() }?.let { return TokenAnswer.Granted(it) }
        val screen = result.getParcelable(AccountManager.KEY_INTENT, Intent::class.java)
            ?: throw StoreException(ErrorCode.UPSTREAM)
        return TokenAnswer.Consent(consent(screen))
    }

    private fun consent(screen: Intent): PendingIntent {
        val component = screen.component
        if (component?.packageName != GMS) throw StoreException(ErrorCode.UPSTREAM)
        val safe = Intent(screen).apply {
            selector = null
            clipData = null
            removeFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            context,
            REQUEST,
            safe,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT,
        )
    }

    companion object {
        private const val TYPE = "com.google"
        private const val GMS = "com.google.android.gms"
        private const val SCOPE = "oauth2:https://www.googleapis.com/auth/googleplay"
        private const val TIMEOUT_SECONDS = 40L
        private const val REQUEST = 1

        internal val PLAY_CERTIFICATE: ByteArray by lazy { Base64.getDecoder().decode(PLAY_CERTIFICATE_BASE64) }

        private const val PLAY_CERTIFICATE_BASE64 =
            "MIIEQzCCAyugAwIBAgIJAMLgh0ZkSjCNMA0GCSqGSIb3DQEBBAUAMHQxCzAJBgNVBAYTAlVTMRMwEQYDVQQIEwpDYWxpZm9ybmlh" +
            "MRYwFAYDVQQHEw1Nb3VudGFpbiBWaWV3MRQwEgYDVQQKEwtHb29nbGUgSW5jLjEQMA4GA1UECxMHQW5kcm9pZDEQMA4GA1UEAxMH" +
            "QW5kcm9pZDAeFw0wODA4MjEyMzEzMzRaFw0zNjAxMDcyMzEzMzRaMHQxCzAJBgNVBAYTAlVTMRMwEQYDVQQIEwpDYWxpZm9ybmlh" +
            "MRYwFAYDVQQHEw1Nb3VudGFpbiBWaWV3MRQwEgYDVQQKEwtHb29nbGUgSW5jLjEQMA4GA1UECxMHQW5kcm9pZDEQMA4GA1UEAxMH" +
            "QW5kcm9pZDCCASAwDQYJKoZIhvcNAQEBBQADggENADCCAQgCggEBAKtWLgDYO6IIrgqWbxJOKdoR8qtW0I9Y4sypEwPpt1TTcvZA" +
            "pxsdyxMJZ2JORland2qSGT2y5b+3JKkedxiLDmpHpDsz2WCbdxgxRczfey5YZnTJ4VZbH0xqWVW/8lGmPav5xVwnIiJS6HXk+BVK" +
            "ZF+JcWjAsb/GEuq/eFdpuzSqeYTcfi6idkyugwfYwXFU1+5fZKUaRKYCwkkFQVfcAs1fXA5V+++FGfvjJ/CxURaSxaBvGdGDhfXE" +
            "28LWuT9ozCl5xw4Yq5OGazvV24mZVSoOO0yZ31j7kYvtwYK6NeADwbSxDdJEqO4k//0zOHKrUiGYXtqw/A0LFFtqoZKFjnkCAQOj" +
            "gdkwgdYwHQYDVR0OBBYEFMd9jMIhF1Ylmn/Tgt9r45jk14alMIGmBgNVHSMEgZ4wgZuAFMd9jMIhF1Ylmn/Tgt9r45jk14aloXik" +
            "djB0MQswCQYDVQQGEwJVUzETMBEGA1UECBMKQ2FsaWZvcm5pYTEWMBQGA1UEBxMNTW91bnRhaW4gVmlldzEUMBIGA1UEChMLR29v" +
            "Z2xlIEluYy4xEDAOBgNVBAsTB0FuZHJvaWQxEDAOBgNVBAMTB0FuZHJvaWSCCQDC4IdGZEowjTAMBgNVHRMEBTADAQH/MA0GCSqG" +
            "SIb3DQEBBAUAA4IBAQBt0lLO74UwLDYKqs6Tm8/yzKkEu116FmH4rkaymUIE0P9KaMftGlMexFlaYjzmB2OxZyl6euNXEsQH8gjw" +
            "yxCUKRJNexBiGcCEyj6z+a1fuHHvkiaai+KL8W1EyNmgjmyy8AW7P+LLlkR+ho5zEHatRbM/YAnqGcFh5iZBqpknHf1SKMXFh4dd" +
            "239FJ1jWYfbMDMy3NS5CTMQ2XFI1MvcyUTdZPErjQfTbQe3aDQsQcafEQPD+nqActifKZ0Np0IS9L9kR/wbNvyz6ENwPiTrjV2KR" +
            "kEjH78ZMcUQXg0L3BYHJ3lc69Vs5Ddf9uUGGMYldX3WfMBEmh/9iFBDAaTCK"
    }
}
