package app.popcan.store.play

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol as HttpProtocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

object Http {
    const val MAX_API_BYTES = 16L shl 20

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
        .protocols(listOf(HttpProtocol.HTTP_2, HttpProtocol.HTTP_1_1))
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    fun api(client: OkHttpClient): OkHttpClient = client.newBuilder()
        .callTimeout(45, TimeUnit.SECONDS)
        .addInterceptor(BodyCap(MAX_API_BYTES))
        .build()
}

class BodyTooLarge : IOException("the answer is over the limit")

class BodyCap(private val limit: Long) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body
        if (body.contentLength() > limit) {
            response.close()
            throw BodyTooLarge()
        }
        val capped = object : ForwardingSource(body.source()) {
            private var seen = 0L

            override fun read(sink: Buffer, byteCount: Long): Long {
                val read = super.read(sink, byteCount)
                if (read > 0) {
                    seen += read
                    if (seen > limit) throw BodyTooLarge()
                }
                return read
            }
        }
        return response.newBuilder()
            .body(capped.buffer().asResponseBody(body.contentType(), body.contentLength()))
            .build()
    }
}
