package app.popcan.store

import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class StoreService : Service() {
    private val binder by lazy {
        StoreBinder(CallerGate(this)) { bytes, listener ->
            runBlocking(Dispatchers.IO) { StoreGraph.get(this@StoreService).dispatcher.handle(bytes, listener) }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        StoreGraph.get(this).close()
        super.onDestroy()
    }
}
