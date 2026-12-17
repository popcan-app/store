package app.popcan.store

import android.app.PendingIntent
import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import app.popcan.store.download.DownloadListener
import app.popcan.store.protocol.ErrorCode
import app.popcan.store.protocol.Protocol
import app.popcan.store.protocol.ResponseEncoder
import java.io.IOException
import kotlinx.serialization.json.JsonObject

class Events(private val target: IBinder?) : DownloadListener {
    override fun changed(status: JsonObject) = send("download", status)

    private fun send(name: String, data: JsonObject) {
        val binder = target ?: return
        val bytes = ResponseEncoder.event(name, data) ?: return
        val parcel = Parcel.obtain()
        try {
            parcel.writeInterfaceToken(Protocol.EVENTS_DESCRIPTOR)
            parcel.writeByteArray(bytes)
            binder.transact(Protocol.TRANSACTION_EVENT, parcel, null, IBinder.FLAG_ONEWAY)
        } catch (_: DeadObjectException) {
            return
        } catch (_: RemoteException) {
            return
        } finally {
            parcel.recycle()
        }
    }
}

class StoreBinder(
    private val gate: CallerGate,
    private val handle: (ByteArray, DownloadListener) -> Reply<PendingIntent>,
) : Binder() {
    init {
        attachInterface(null, Protocol.DESCRIPTOR)
    }

    public override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (!gate.admits(getCallingUid())) throw SecurityException("only the Popcan system app may call the store")
        if (code == INTERFACE_TRANSACTION) {
            reply?.writeString(Protocol.DESCRIPTOR)
            return true
        }
        if (code != Protocol.TRANSACTION_CALL || reply == null || flags and FLAG_ONEWAY != 0) return false
        data.enforceInterface(Protocol.DESCRIPTOR)
        if (data.dataSize() > Protocol.MAX_REQUEST_BYTES + OVERHEAD_BYTES) {
            write(reply, Reply(ResponseEncoder.error(null, ErrorCode.INVALID_REQUEST)))
            return true
        }
        val version = data.readInt()
        if (version != Protocol.VERSION) {
            write(reply, Reply(ResponseEncoder.error(null, ErrorCode.UNSUPPORTED_VERSION)))
            return true
        }
        val request = data.createByteArray()
        val events = data.readStrongBinder()
        val identity = clearCallingIdentity()
        try {
            val answer = if (request == null) {
                Reply(ResponseEncoder.error(null, ErrorCode.INVALID_REQUEST))
            } else {
                handle(request, Events(events))
            }
            write(reply, answer)
        } finally {
            restoreCallingIdentity(identity)
        }
        return true
    }

    private fun write(reply: Parcel, answer: Reply<PendingIntent>) {
        val file = try {
            answer.file?.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        } catch (_: IOException) {
            write(reply, Reply(ResponseEncoder.error(null, ErrorCode.STORAGE)))
            return
        }
        reply.writeNoException()
        reply.writeByteArray(answer.body)
        reply.writeTypedObject(answer.screen, 0)
        reply.writeTypedObject(file, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
    }

    private companion object {
        const val OVERHEAD_BYTES = 1024
    }
}
