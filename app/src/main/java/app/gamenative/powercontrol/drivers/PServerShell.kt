package app.gamenative.powercontrol.drivers

import android.annotation.SuppressLint
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import timber.log.Timber
import java.nio.charset.Charset

@SuppressLint("DiscouragedPrivateApi", "PrivateApi")
object PServerShell {
    private const val TAG = "PServerShell"
    private const val SERVICE = "PServerBinder"

    private const val CMD_TRANSACTION = 0

    @Volatile
    private var cachedBinder: IBinder? = null

    fun isAvailable(): Boolean = binder() != null

    fun run(command: String): String? = transact(command).getOrNull()

    fun transact(command: String): Result<String?> {
        val binder = binder()
            ?: return Result.failure(IllegalStateException("PServer binder not available"))

        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeStringArray(arrayOf(command, "1"))
            binder.transact(CMD_TRANSACTION, data, reply, 0)
            return Result.success(decodeReply(reply))
        } catch (e: DeadObjectException) {
            Timber.tag(TAG).e(e, "PServer binder died during transaction, retrying once")
            cachedBinder = null
            val retry = binder() ?: return Result.failure(e)
            return runCatching {
                data.writeStringArray(arrayOf(command, "1"))
                retry.transact(CMD_TRANSACTION, data, reply, 0)
                decodeReply(reply)
            }.onFailure { Timber.tag(TAG).e(it, "Retry after a fresh binder failed") }
        } catch (throwable: Throwable) {
            Timber.tag(TAG).e(throwable, "Failed to execute command via PServer: $command")
            return Result.failure(throwable)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun binder(): IBinder? {
        cachedBinder?.let { if (it.isBinderAlive) return it }
        val binder = runCatching {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val getService = serviceManager.getDeclaredMethod("getService", String::class.java)
            getService.invoke(serviceManager, SERVICE) as IBinder
        }.getOrNull()
        cachedBinder = binder
        return binder
    }

    private fun decodeReply(reply: Parcel): String? =
        reply.createByteArray()
            ?.toString(Charset.defaultCharset())
            ?.trim()
            ?.let { if (it == "null") null else it }
}
