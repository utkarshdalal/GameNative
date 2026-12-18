package app.gamenative.neuralscale

import app.gamenative.powercontrol.drivers.PServerShell
import timber.log.Timber
import java.io.File

object NeuralScaleNpu {
    private const val TAG = "NeuralScaleNpu"
    private const val DIR = "npu"
    private const val ENABLE_SCRIPT = "npu-enable.sh"
    private const val DISABLE_SCRIPT = "npu-disable.sh"

    data class Outcome(val kind: String, val fields: Map<String, String>) {
        val ok: Boolean get() = kind == "ok"
        val off: Boolean get() = kind == "off"
        val skipped: Boolean get() = kind == "skip"

        fun field(key: String): String = fields[key].orEmpty()
    }

    fun isAvailable(payloadDir: File): Boolean =
        script(payloadDir, ENABLE_SCRIPT).isFile && PServerShell.isAvailable()

    fun enable(payloadDir: File): Outcome? =
        run(payloadDir, ENABLE_SCRIPT)?.also { outcome ->
            when {
                outcome.ok -> {
                    sessionDir = payloadDir
                    Timber.tag(TAG).i("NPU on (${outcome.field("state")}, ${outcome.field("dev")})")
                }
                outcome.skipped -> Timber.tag(TAG).i("NPU not switched: ${outcome.field("reason")}")
                else -> Timber.tag(TAG).w("NPU enable failed: ${outcome.fields}")
            }
        }

    fun endSession() {
        val dir = sessionDir ?: return
        sessionDir = null
        Thread({ disable(dir) }, "NeuralScaleNpu-off").apply { isDaemon = true }.start()
    }

    fun disable(payloadDir: File): Outcome? =
        run(payloadDir, DISABLE_SCRIPT)?.also { outcome ->
            if (outcome.off) {
                Timber.tag(TAG).i("NPU off (${outcome.field("state")})")
            } else {
                Timber.tag(TAG).w("NPU disable failed: ${outcome.fields}")
            }
        }

    @Volatile
    private var sessionDir: File? = null

    private fun script(payloadDir: File, name: String): File = File(File(payloadDir, DIR), name)

    private fun run(payloadDir: File, name: String): Outcome? {
        val script = script(payloadDir, name)
        if (!script.isFile) {
            Timber.tag(TAG).d("$name missing from the payload, nothing to switch")
            return null
        }
        if (!PServerShell.isAvailable()) {
            Timber.tag(TAG).d("PServer binder absent, ${script.name} not run")
            return null
        }
        val line = PServerShell.run("/system/bin/sh '${script.absolutePath}'")
        if (line == null) {
            Timber.tag(TAG).w("${script.name} produced no output")
            return null
        }
        return parse(line)
    }

    internal fun parse(line: String): Outcome? {
        val parts = line.trim().removePrefix("NPU ").split(' ')
        if (!line.trim().startsWith("NPU ")) return null
        val kind = parts.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val fields = parts.drop(1).mapNotNull { token ->
            val at = token.indexOf('=')
            if (at <= 0) null else token.substring(0, at) to token.substring(at + 1)
        }.toMap()
        return Outcome(kind, fields)
    }
}
