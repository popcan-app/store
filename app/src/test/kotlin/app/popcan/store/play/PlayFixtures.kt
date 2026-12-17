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
import com.aurora.gplayapi.proto.v2.UrlWrapper
import com.aurora.gplayapi.session.AnonymousSession
import com.aurora.gplayapi.session.AuthenticatedSession
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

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

    fun listed(name: String, pad: String = "", many: Int = 1): ItemResponse.Item {
        val plain = item(name)
        val regional = plain.metadata.regionalMetadata.toBuilder()
            .setRating(
                ItemResponse.Rating.newBuilder()
                    .setStarRating(4.5f).setRatingCount(100)
                    .setRatingOneStar(5).setRatingTwoStar(4).setRatingThreeStar(6).setRatingFourStar(15).setRatingFiveStar(70),
            )
            .setContentRating(
                ItemResponse.ContentRating.newBuilder()
                    .setTitle("Rated for 7+$pad").setRecommendation("Mild violence$pad").setDescription("Users interact$pad"),
            )
        val generic = plain.metadata.genericMetadata.toBuilder()
            .setDownloads(ItemResponse.GenericMetadata.Downloads.newBuilder().setCountRounded(1_000_000).setLabelAbbreviated("1M$pad"))
            .setContainsAds(ItemResponse.GenericMetadata.ContainsAds.getDefaultInstance())
            .setInAppPurchases(ItemResponse.GenericMetadata.InAppPurchases.newBuilder().setPriceRange("$1.00 - $9.00$pad"))
            .setPrivacyPolicy(
                ItemResponse.PrivacyPolicy.newBuilder().setTarget(
                    ItemResponse.PrivacyPolicy.Target.newBuilder().setPolicy(UrlWrapper.newBuilder().setUrl("https://example.com/privacy")),
                ),
            )
            .setDeveloperInfo(
                ItemResponse.DeveloperInfo.newBuilder()
                    .setEmail("help@example.com")
                    .setWebsite("https://example.com")
                    .setMetadata(
                        ItemResponse.DeveloperInfo.Metadata.newBuilder()
                            .setAddress("1 Example Street\nExample Town$pad").setPhone("+1 555 0100$pad"),
                    ),
            )
            .setPermissionWrapper(
                ItemResponse.GenericMetadata.PermissionWrapper.newBuilder()
                    .addPermissions(text("android.permission.CAMERA"))
                    .addPermissions(text("android.permission.CAMERA"))
                    .addPermissions(text("not a permission"))
                    .addAllPermissions(if (many > 1) List(many) { text("com.example." + "p".repeat(180) + it) } else emptyList()),
            )
            .setDataSafety(
                ItemResponse.DataSafety.newBuilder()
                    .setSections(
                        ItemResponse.DataSafety.Sections.newBuilder()
                            .setShared(ItemResponse.DataSafety.Section.newBuilder().setTitle("No data shared$pad"))
                            .setCollected(collected(pad, many)),
                    )
                    .setSecurity(
                        ItemResponse.DataSafety.Security.newBuilder().setTitle("Security practices$pad").addAllPractices(
                            List(many) {
                                ItemResponse.DataSafety.Security.Practice.newBuilder()
                                    .setTitle("Data is encrypted in transit$pad")
                                    .setDescription(html("A secure connection$pad"))
                                    .build()
                            },
                        ),
                    ),
            )
            .setDataDeletion(
                ItemResponse.GenericMetadata.DataDeletionWrapper.newBuilder().setDeletion(
                    ItemResponse.GenericMetadata.DataDeletion.newBuilder().setUrls(
                        ItemResponse.GenericMetadata.DeletionUrls.newBuilder().setLinks(
                            ItemResponse.GenericMetadata.DeletionLinks.newBuilder()
                                .setAccountDeletionUrl("https://example.com/delete")
                                .setDataDeletionUrl("javascript:alert(1)"),
                        ),
                    ),
                ),
            )
        if (pad.isNotEmpty()) {
            regional.setDescription(text(pad))
            generic.setUpdateInfo(ItemResponse.GenericMetadata.UpdateInfo.newBuilder().setChangelog(pad).setLastUpdated(pad))
        }
        return plain.toBuilder()
            .setMetadata(plain.metadata.toBuilder().setRegionalMetadata(regional).setGenericMetadata(generic))
            .build()
    }

    private fun collected(pad: String, many: Int) = ItemResponse.DataSafety.Section.newBuilder()
        .setTitle("Data collected$pad")
        .setDescription(html("Data this app may collect$pad"))
        .addAllEntries(
            List(many) {
                ItemResponse.DataSafety.Entry.newBuilder()
                    .setHeader(ItemResponse.DataSafety.Entry.Header.newBuilder().setName("Location$pad"))
                    .addData(
                        ItemResponse.DataSafety.Entry.DataPoint.newBuilder()
                            .setName("Approximate location$pad").setPurposes("App functionality$pad").setOptional(1),
                    )
                    .build()
            },
        )

    private fun html(value: String) = ItemResponse.DataSafety.Html.newBuilder().setHtml(value)

    fun reviews(packageName: String, payload: String?): ByteArray {
        val frame = JsonArray(
            listOf("wrb.fr", "oCPfdb", payload, null, null, null, "Reviews@$packageName").map(::JsonPrimitive),
        )
        return ")]}'\n\n100\n${JsonArray(listOf(frame))}\n".encodeToByteArray()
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
