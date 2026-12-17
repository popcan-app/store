package app.popcan.store.play

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.net.HttpResponse
import com.aurora.gplayapi.net.PlayRequest
import com.aurora.gplayapi.proto.AndroidAppDeliveryData
import com.aurora.gplayapi.proto.DeliveryResponse as AccountDelivery
import com.aurora.gplayapi.proto.Payload as AccountPayload
import com.aurora.gplayapi.proto.ResponseWrapper
import com.aurora.gplayapi.proto.v2.AppDelivery
import com.aurora.gplayapi.proto.v2.DeliveryResponse
import com.aurora.gplayapi.proto.v2.EncryptionParams
import com.aurora.gplayapi.proto.v2.ItemResponse
import com.aurora.gplayapi.proto.v2.Payload
import com.aurora.gplayapi.proto.v2.PlayResponse
import com.aurora.gplayapi.proto.v2.SplitDelivery
import com.aurora.gplayapi.proto.v2.StringWrapper
import com.aurora.gplayapi.session.AnonymousSession
import com.aurora.gplayapi.session.AuthenticatedSession
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

class FakeEngine(private val answer: (PlayRequest) -> HttpResponse) : HttpEngine {
    val requests = CopyOnWriteArrayList<PlayRequest>()

    val paths get() = requests.map { it.url.substringAfter("://") }

    override suspend fun execute(request: PlayRequest): HttpResponse {
        requests += request
        return answer(request)
    }
}

object PlayFixtures {
    val device get() = DeviceRegistry.default
    val locale: Locale = Locale.US

    fun ok(body: ByteArray) = HttpResponse(200, body)

    fun resource(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/$name")).use { it.readBytes() }

    fun anonymous(minted: Long = 0) = AnonymousSession(
        device = device,
        locale = locale,
        gsfId = "1a2b",
        deviceConfigToken = "config",
        checkinConsistencyToken = "checkin",
        mintedAtMillis = minted,
    )

    fun account(email: String = "owner@example.com", auth: String = "auth-1", aas: String? = null, gsfId: String = "3c4d") =
        AuthenticatedSession(
            email = email,
            authToken = auth,
            aasToken = aas,
            device = device,
            locale = locale,
            gsfId = gsfId,
            deviceConfigToken = "config",
            checkinConsistencyToken = "checkin",
        )

    fun item(name: String, micros: Long = 0, version: Long = 12, signedIn: Boolean = false): ItemResponse.Item {
        val regional = ItemResponse.RegionalMetadata.newBuilder()
            .setAppName(text("Example \u0000app"))
            .setPrice(
                ItemResponse.Price.newBuilder().setOfferWrapper(
                    ItemResponse.Price.OfferWrapper.newBuilder().addOffer(
                        ItemResponse.Price.OfferWrapper.Offer.newBuilder().setAmount(
                            ItemResponse.Price.OfferWrapper.Offer.Amount.newBuilder().setMoney(
                                ItemResponse.Price.OfferWrapper.Offer.Amount.Money.newBuilder()
                                    .setMicros(micros)
                                    .setFormattedAmount(if (micros == 0L) "" else "$1.00"),
                            ),
                        ),
                    ),
                ),
            )
        if (signedIn) regional.signedIn = ItemResponse.SignedIn.newBuilder().setValue(1).build()
        val generic = ItemResponse.GenericMetadata.newBuilder()
            .setVersionInfo(
                ItemResponse.GenericMetadata.VersionInfo.newBuilder().setVersionCode(version).setVersionString("1.2").setOfferType(1),
            )
            .setCertificateWrapper(
                ItemResponse.CertificateWrapper.newBuilder()
                    .addCertificateSet(
                        ItemResponse.CertificateWrapper.CertificateSet.newBuilder()
                            .setSha1(encoded(ByteArray(20) { 1 }))
                            .setSha256(encoded(ByteArray(32) { 2 })),
                    )
                    .addCertificateSet(ItemResponse.CertificateWrapper.CertificateSet.newBuilder().setSha256("not base64 !")),
            )
        return ItemResponse.Item.newBuilder().setMetadata(
            ItemResponse.Item.MetadataWrapper.newBuilder()
                .setPackageName(text(name))
                .setRegionalMetadata(regional)
                .setGenericMetadata(generic),
        ).build()
    }

    fun items(vararg items: ItemResponse.Item): ByteArray =
        ItemResponse.newBuilder().apply { items.forEach(::addItem) }.build().toByteArray()

    fun delivery(sha256: ByteArray, size: Long, status: Int = 1, served: Int = 12, encrypted: Boolean = false): ByteArray {
        val app = AppDelivery.newBuilder()
            .setDownloadUrl("https://play.googleapis.com/download/base")
            .setDownloadSize(size)
            .setSha256Hash(encoded(sha256))
            .setServedVersionCode(served)
            .addSplitDelivery(
                SplitDelivery.newBuilder()
                    .setName("config.arm64_v8a")
                    .setDownloadUrl("https://play.googleapis.com/download/split")
                    .setDownloadSize(size)
                    .setSha256(encoded(sha256)),
            )
        if (encrypted) app.encryptionParams = EncryptionParams.newBuilder().setVersion(1).setEncryptionKey("k").build()
        return PlayResponse.newBuilder().setPayload(
            Payload.newBuilder().setDeliveryResponse(DeliveryResponse.newBuilder().setStatus(status).setAppDelivery(app)),
        ).build().toByteArray()
    }

    fun accountDelivery(sha256: ByteArray, size: Long, status: Int = 1): ByteArray =
        ResponseWrapper.newBuilder().setPayload(
            AccountPayload.newBuilder().setDeliveryResponse(
                AccountDelivery.newBuilder().setStatus(status).setAppDeliveryData(
                    AndroidAppDeliveryData.newBuilder()
                        .setDownloadUrl("https://play.googleapis.com/download/base")
                        .setDownloadSize(size)
                        .setSha256(encoded(sha256)),
                ),
            ),
        ).build().toByteArray()

    private fun text(value: String) = StringWrapper.newBuilder().setData(value).build()

    private fun encoded(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
