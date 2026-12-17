package app.popcan.store

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

class CallerGate(private val systemApp: () -> SystemApp?) {
    class SystemApp(val uid: Int, val isSystem: Boolean, val isUpdated: Boolean)

    constructor(context: Context) : this({ find(context.packageManager) })

    fun admits(uid: Int): Boolean {
        val app = systemApp() ?: return false
        return app.isSystem && !app.isUpdated && uid == app.uid
    }

    companion object {
        const val SYSTEM_APP = "app.popcan.device"

        private fun find(manager: PackageManager): SystemApp? = try {
            val info = manager.getApplicationInfo(SYSTEM_APP, PackageManager.ApplicationInfoFlags.of(0))
            SystemApp(
                uid = info.uid,
                isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                isUpdated = info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
            )
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
