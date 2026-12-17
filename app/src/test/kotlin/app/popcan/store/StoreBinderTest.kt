package app.popcan.store

import android.app.Activity
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.app.PendingIntent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.window.OnBackInvokedCallback
import app.popcan.store.auth.SignInActivity
import app.popcan.store.auth.SignInState
import app.popcan.store.protocol.Protocol
import java.io.File
import java.io.FileInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StoreBinderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val calls = ArrayList<String>()
    private var answer = Reply<PendingIntent>("""{"v":1}""".encodeToByteArray())
    private val binder = StoreBinder(CallerGate(context)) { bytes, _ ->
        calls += bytes.decodeToString()
        answer
    }

    @Suppress("DEPRECATION")
    private fun install(name: String, uid: Int, flags: Int, certificate: String = "aa") {
        val info = PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().also {
                it.packageName = name
                it.uid = uid
                it.flags = flags
            }
            signatures = arrayOf(Signature(certificate))
            signingInfo = SigningInfo(3, listOf(Signature(certificate)), null, null)
        }
        shadowOf(context.packageManager).installPackage(info)
        shadowOf(context.packageManager).setPackagesForUid(uid, name)
    }

    @Before
    fun systemApp() = install(CallerGate.SYSTEM_APP, SYSTEM_APP_UID, ApplicationInfo.FLAG_SYSTEM)

    private fun request(body: ByteArray? = "{}".encodeToByteArray(), token: String = Protocol.DESCRIPTOR, version: Int = 1): Parcel =
        Parcel.obtain().apply {
            writeInterfaceToken(token)
            writeInt(version)
            writeByteArray(body)
            writeStrongBinder(null)
            setDataPosition(0)
        }

    private fun transact(uid: Int, data: Parcel = request(), code: Int = Protocol.TRANSACTION_CALL, flags: Int = 0): Parcel? {
        ShadowBinder.setCallingUid(uid)
        val reply = Parcel.obtain()
        return if (binder.onTransact(code, data, reply, flags)) reply.also { it.setDataPosition(0) } else null
    }

    private fun body(reply: Parcel?): String {
        checkNotNull(reply).readException()
        return reply.createByteArray()!!.decodeToString()
    }

    @Test
    fun theSystemAppIsServed() {
        assertEquals("""{"v":1}""", body(transact(SYSTEM_APP_UID)))
        assertEquals(listOf("{}"), calls)
    }

    @Test
    fun everyOtherCallerIsRefusedOnEveryTransaction() {
        install("com.example.twin", 10101, ApplicationInfo.FLAG_SYSTEM)
        install("com.example.stranger", 10102, 0, "bb")
        assertEquals(PackageManager.SIGNATURE_MATCH, context.packageManager.checkSignatures(CallerGate.SYSTEM_APP, "com.example.twin"))
        val strangers = listOf(10101, 10102, 0, 1000, 2000, 1_000_000 + SYSTEM_APP_UID, -1, android.os.Process.myUid())
        val codes = listOf(
            Protocol.TRANSACTION_CALL, 2, IBinder.INTERFACE_TRANSACTION, IBinder.DUMP_TRANSACTION, IBinder.PING_TRANSACTION, 0x5f434d44,
        )
        for (uid in strangers) {
            for (code in codes) assertThrows("$uid $code", SecurityException::class.java) { transact(uid, code = code) }
        }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aReplacedSystemAppIsRefused() {
        install(CallerGate.SYSTEM_APP, SYSTEM_APP_UID, 0)
        assertThrows(SecurityException::class.java) { transact(SYSTEM_APP_UID) }
        install(CallerGate.SYSTEM_APP, SYSTEM_APP_UID, ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)
        assertThrows(SecurityException::class.java) { transact(SYSTEM_APP_UID) }
        shadowOf(context.packageManager).removePackage(CallerGate.SYSTEM_APP)
        assertThrows(SecurityException::class.java) { transact(SYSTEM_APP_UID) }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aCopyInAnotherUserServesNobody() {
        install(CallerGate.SYSTEM_APP, 1_000_000 + SYSTEM_APP_UID, ApplicationInfo.FLAG_SYSTEM)
        assertThrows(SecurityException::class.java) { transact(1_000_000 + SYSTEM_APP_UID) }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun theCheckRunsOnEveryCallNotOncePerBinding() {
        assertNotNull(transact(SYSTEM_APP_UID))
        assertThrows(SecurityException::class.java) { transact(10102) }
        assertNotNull(transact(SYSTEM_APP_UID))
        assertEquals(2, calls.size)
    }

    @Test
    fun malformedTransactionsNeverReachTheStore() {
        assertTrue("invalid_request" in body(transact(SYSTEM_APP_UID, request(ByteArray(Protocol.MAX_REQUEST_BYTES + 2048)))))
        assertTrue("invalid_request" in body(transact(SYSTEM_APP_UID, request(null))))
        assertTrue("unsupported_version" in body(transact(SYSTEM_APP_UID, request(version = 2))))
        assertThrows(SecurityException::class.java) { transact(SYSTEM_APP_UID, request(token = "other")) }
        assertNull(transact(SYSTEM_APP_UID, flags = IBinder.FLAG_ONEWAY))
        assertNull(transact(SYSTEM_APP_UID, code = 2))
        assertNull(transact(SYSTEM_APP_UID, code = IBinder.DUMP_TRANSACTION))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun filesAreHandedOverReadOnly() {
        val file = File.createTempFile("store", "part").apply { writeText("apk") }
        answer = Reply("{}".encodeToByteArray(), file = file)
        val reply = checkNotNull(transact(SYSTEM_APP_UID))
        body(reply)
        assertNull(reply.readTypedObject(PendingIntent.CREATOR))
        val descriptor = checkNotNull(reply.readTypedObject(ParcelFileDescriptor.CREATOR))
        assertEquals("apk", FileInputStream(descriptor.fileDescriptor).readBytes().decodeToString())
        assertThrows(java.io.IOException::class.java) { java.io.FileOutputStream(descriptor.fileDescriptor).write(1) }
        file.delete()
        assertTrue("storage" in body(transact(SYSTEM_APP_UID)))
    }

    @Test
    fun theManifestHasNoOtherDoor() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.PackageInfoFlags.of(
                (PackageManager.GET_SERVICES or PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS).toLong(),
            ),
        )
        assertEquals(listOf(StoreService::class.java.name), info.services!!.filter { it.exported }.map { it.name })
        assertEquals("android.permission.INSTALL_PACKAGES", info.services!!.single().permission)
        assertEquals(listOf(SignInActivity::class.java.name), info.activities!!.map { it.name })
        assertFalse(info.activities!!.single().exported)
        assertTrue(info.receivers.isNullOrEmpty())
        assertTrue(info.providers.isNullOrEmpty())
        assertEquals(setOf("android.permission.INTERNET", "android.permission.GET_ACCOUNTS_PRIVILEGED"), info.requestedPermissions!!.toSet())
        assertNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
    }

    @Test
    fun theServiceAnswersOnlyTheSystemApp() {
        val service = Robolectric.buildService(StoreService::class.java).create().get()
        val bound = service.onBind(android.content.Intent()) as StoreBinder
        fun hello(uid: Int): Parcel {
            ShadowBinder.setCallingUid(uid)
            val data = request("""{"v":1,"id":"a","method":"auth.status"}""".encodeToByteArray())
            val reply = Parcel.obtain()
            assertTrue(bound.onTransact(Protocol.TRANSACTION_CALL, data, reply, 0))
            return reply.also { it.setDataPosition(0) }
        }
        assertThrows(SecurityException::class.java) { hello(10102) }
        assertTrue("\"mode\":\"none\"" in body(hello(SYSTEM_APP_UID)))
    }

    @Test
    fun startingTheServiceDoesNotKeepItAlive() {
        val service = Robolectric.buildService(StoreService::class.java).create().get()
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 7))
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(7, shadowOf(service).stopSelfId)
    }

    @Test
    fun theSignInScreenNeedsATicket() {
        val intent = android.content.Intent().setComponent(ComponentName(context, SignInActivity::class.java)).putExtra(SignInActivity.EXTRA_TICKET, "guess")
        val activity = Robolectric.buildActivity(SignInActivity::class.java, intent).create().get()
        assertTrue(activity.isFinishing)
    }

    @Test
    fun backReturnsToThePreviousPageBeforeItClosesTheSignIn() {
        useAndroidsNewBack()
        val flow = StoreGraph.get(context).signIn
        val intent = Intent(context, SignInActivity::class.java).putExtra(SignInActivity.EXTRA_TICKET, flow.begin())
        val activity = Robolectric.buildActivity(SignInActivity::class.java, intent).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val page = shadowOf(pageOf(activity.window.decorView))
        page.pushEntryToHistory("https://accounts.google.com/v3/signin/identifier")
        page.pushEntryToHistory("https://accounts.google.com/v3/signin/challenge/pwd")

        back(activity)
        assertEquals(1, page.goBackInvocations)
        assertEquals(SignInState.OPEN, flow.state)

        while (pageOf(activity.window.decorView).canGoBack()) back(activity)
        assertFalse(activity.isFinishing)
        back(activity)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun aClosedSignInTakesNoMoreCookies() {
        val cookies = CookieManager.getInstance()
        val flow = StoreGraph.get(context).signIn
        val intent = Intent(context, SignInActivity::class.java).putExtra(SignInActivity.EXTRA_TICKET, flow.begin())
        val controller = Robolectric.buildActivity(SignInActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(cookies.acceptCookie())
        cookies.setCookie("https://accounts.google.com/", "a=b")
        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(cookies.hasCookies())
        assertFalse(cookies.acceptCookie())
    }

    @Test
    fun anOldSignInDoesNotDisturbTheNewOne() {
        val cookies = CookieManager.getInstance()
        val flow = StoreGraph.get(context).signIn
        fun open() = Robolectric.buildActivity(
            SignInActivity::class.java,
            Intent(context, SignInActivity::class.java).putExtra(SignInActivity.EXTRA_TICKET, flow.begin()),
        ).setup().also { shadowOf(Looper.getMainLooper()).idle() }
        val old = open()
        val new = open()
        cookies.setCookie("https://accounts.google.com/", "a=b")
        old.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(cookies.acceptCookie())
        assertTrue(cookies.hasCookies())
        assertEquals(SignInState.OPEN, flow.state)
        new.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(cookies.hasCookies())
    }

    private fun useAndroidsNewBack() {
        val info = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName)
        val enabled = ActivityInfo::class.java.getField("PRIVATE_FLAG_ENABLE_ON_BACK_INVOKED_CALLBACK").getInt(null)
        for (activity in checkNotNull(info.activities)) ActivityInfo::class.java.getField("privateFlags").setInt(activity, enabled)
    }

    private fun pageOf(view: View): WebView {
        val views = generateSequence(listOf(view)) { level ->
            level.filterIsInstance<ViewGroup>().flatMap { group -> List(group.childCount, group::getChildAt) }.ifEmpty { null }
        }
        return views.flatten().filterIsInstance<WebView>().single()
    }

    private fun back(activity: Activity) {
        val root = View::class.java.getMethod("getViewRootImpl").invoke(activity.window.decorView)
        val dispatcher = root.javaClass.getMethod("getOnBackInvokedDispatcher").invoke(root)
        (dispatcher.javaClass.getMethod("getTopCallback").invoke(dispatcher) as OnBackInvokedCallback).onBackInvoked()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private companion object {
        const val SYSTEM_APP_UID = 10026
    }
}
