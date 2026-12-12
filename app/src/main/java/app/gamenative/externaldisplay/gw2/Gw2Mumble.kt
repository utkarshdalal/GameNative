package app.gamenative.externaldisplay.gw2

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One snapshot of GW2's MumbleLink data, as far as the map needs it. */
data class Gw2MumbleState(
    val tick: Int,
    val mapId: Int,
    /** Player position in continent coordinates (the same units as the map tiles). */
    val playerX: Float,
    val playerY: Float,
    /** Direction the character faces, on the map: x to the east, y to the south. */
    val facingX: Float,
    val facingY: Float,
    val uiState: Int,
    /** Character position inside the current map, in meters (MumbleLink fAvatarPosition x and z). */
    /** Current mount: 0 none, 1 Jackal, 2 Griffon, 3 Springer, 4 Skimmer, 5 Raptor, 6 Roller Beetle, 7 Warclaw, 8 Skyscale, 9 Skiff, 10 Siege Turtle. */
    val mountIndex: Int = 0,
    /** Camera look direction on the map plane (x east, y south), for the view cone. */
    val cameraX: Float = 0f,
    val cameraY: Float = 0f,
    val avatarX: Float = 0f,
    val avatarZ: Float = 0f,
    /** From the identity JSON: 1 Guardian, 2 Warrior, 3 Engineer, 4 Ranger, 5 Thief, 6 Elementalist, 7 Mesmer, 8 Necromancer, 9 Revenant. */
    val profession: Int = 0,
    /** Elite specialization id (0 when none). */
    val spec: Int = 0,
    val characterName: String = "",
)

/**
 * Starts gw2pad_mumble.exe inside Wine. It copies GW2's MumbleLink data into
 * imagefs/gw2pad/mumble.bin, which [Gw2MumbleReader] reads.
 */
object Gw2MumbleHelper {
    private const val ASSET = "gw2/gw2pad_mumble.exe"
    private const val EXE_NAME = "gw2pad_mumble.exe"

    /** Folder shared with Wine: Z:\gw2pad inside the game, imagefs/gw2pad on Android. */
    fun folder(context: Context): File = File(context.filesDir, "imagefs/gw2pad")

    fun dataFile(context: Context): File = File(folder(context), "mumble.bin")

    /**
     * Copies the helper next to the game and starts it in the background.
     * [exec] runs a command in the game's Wine environment and blocks until it ends.
     */
    fun launch(context: Context, exec: (String) -> Unit) {
        try {
            val dir = folder(context)
            dir.mkdirs()
            dataFile(context).delete()
            context.assets.open(ASSET).use { input ->
                File(dir, EXE_NAME).outputStream().use { input.copyTo(it) }
            }
        } catch (e: Exception) {
            Timber.w(e, "GW2 pad: could not install the MumbleLink helper")
            return
        }
        Thread({
            try {
                // Give Wine a moment to come up with the game before adding a second program.
                Thread.sleep(8_000)
                exec("wine z:\\gw2pad\\$EXE_NAME")
            } catch (e: Exception) {
                Timber.w(e, "GW2 pad: MumbleLink helper stopped")
            }
        }, "gw2pad-mumble").apply { isDaemon = true }.start()
    }
}

/** Polls mumble.bin and reports changes on the main thread. */
class Gw2MumbleReader(context: Context, private val onUpdate: (Gw2MumbleState?) -> Unit) {
    private val file = Gw2MumbleHelper.dataFile(context)
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var lastTick = -1
    private var lastUpdateAt = 0L

    private val poll = object : Runnable {
        override fun run() {
            readOnce()
            worker?.postDelayed(this, POLL_MS)
        }
    }

    fun start() {
        if (thread != null) return
        val t = HandlerThread("gw2pad-mumble-reader").apply { start() }
        thread = t
        worker = Handler(t.looper).also { it.post(poll) }
    }

    fun stop() {
        worker?.removeCallbacks(poll)
        thread?.quitSafely()
        thread = null
        worker = null
    }

    private fun readOnce() {
        if (!file.exists()) {
            report(null)
            return
        }
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            return
        }
        val state = parse(bytes)
        if (state == null || state.tick == lastTick) {
            // No new frame for a while: GW2 is closed or on a loading screen.
            if (System.currentTimeMillis() - lastUpdateAt > STALE_MS) report(null)
            return
        }
        val firstLook = !seenTick
        seenTick = true
        lastTick = state.tick
        // The file can be left over from an earlier session: only trust it once the tick moves.
        if (firstLook) {
            if (System.currentTimeMillis() - lastUpdateAt > STALE_MS) report(null)
            return
        }
        lastUpdateAt = System.currentTimeMillis()
        reportedNull = false
        main.post { onUpdate(state) }
    }

    private var reportedNull = false
    private var seenTick = false
    private fun report(state: Gw2MumbleState?) {
        if (state == null) {
            if (reportedNull) return
            reportedNull = true
        } else {
            reportedNull = false
        }
        main.post { onUpdate(state) }
    }

    companion object {
        /** Read often: the helper writes ~50 times a second, and every sample makes the arrow glide better. */
        private const val POLL_MS = 20L
        /** GW2 stops updating the link on loading screens; this long without a new frame counts as one. */
        private const val STALE_MS = 2_000L

        /** Byte offsets in GW2's LinkedMem struct; the context block starts at 1108. */
        private const val OFF_TICK = 4
        private const val OFF_FRONT = 20
        private const val OFF_CAMERA_FRONT = 568
        private const val OFF_CONTEXT = 1108
        private const val OFF_IDENTITY = 592
        private const val IDENTITY_CHARS = 256

        fun parse(bytes: ByteArray): Gw2MumbleState? {
            if (bytes.size < OFF_CONTEXT + 88) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val tick = b.getInt(OFF_TICK)
            val mapId = b.getInt(OFF_CONTEXT + 28)
            if (tick == 0 || mapId == 0) return null
            // MumbleLink is x = east, y = up, z = north. On the map, y points south.
            val frontX = b.getFloat(OFF_FRONT)
            val frontZ = b.getFloat(OFF_FRONT + 8)
            // identity: UTF-16 JSON such as {"name":"...","profession":1,"spec":27,...}
            var profession = 0
            var spec = 0
            var name = ""
            try {
                val chars = StringBuilder()
                for (i in 0 until IDENTITY_CHARS) {
                    val ch = b.getChar(OFF_IDENTITY + i * 2)
                    if (ch.code == 0) break
                    chars.append(ch)
                }
                if (chars.isNotEmpty()) {
                    val json = org.json.JSONObject(chars.toString())
                    profession = json.optInt("profession", 0)
                    spec = json.optInt("spec", 0)
                    name = json.optString("name", "")
                }
            } catch (_: Exception) {
            }
            return Gw2MumbleState(
                tick = tick,
                mapId = mapId,
                playerX = b.getFloat(OFF_CONTEXT + 60),
                playerY = b.getFloat(OFF_CONTEXT + 64),
                facingX = frontX,
                facingY = -frontZ,
                uiState = b.getInt(OFF_CONTEXT + 48),
                mountIndex = b.get(OFF_CONTEXT + 84).toInt() and 0xFF,
                cameraX = b.getFloat(OFF_CAMERA_FRONT),
                cameraY = -b.getFloat(OFF_CAMERA_FRONT + 8),
                avatarX = b.getFloat(8),
                avatarZ = b.getFloat(16),
                profession = profession,
                spec = spec,
                characterName = name,
            )
        }
    }
}
