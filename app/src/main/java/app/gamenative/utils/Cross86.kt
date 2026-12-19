package app.gamenative.utils

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.winlator.container.Container
import com.winlator.core.SharedComponents
import com.winlator.core.TarCompressorUtils
import com.winlator.core.WineRegistryEditor
import com.winlator.xenvironment.ImageFs
import timber.log.Timber
import java.io.File

/**
 * cross86: an x86/x86-64 to ARM64 translator that stands in for FEXCore on both sides of an
 * arm64ec prefix. The WoW64 (32-bit) side is chosen through HODLL, the arm64ec (64-bit) side
 * through the default value of the Wow64\amd64 key that ntdll reads at process init.
 */
object Cross86 {

    private const val TAG = "Cross86"

    const val EMULATOR = "Cross86"
    const val VERSION = "28bf326e"
    const val WOW64_DLL = "cross86-wow64.dll"
    const val ARM64EC_DLL = "cross86-arm64ec.dll"

    /** Key `load_arm64ec_module` in ntdll reads; its default value names the arm64ec translator. */
    @VisibleForTesting
    const val ARM64EC_MODULE_KEY = "Software\\Microsoft\\Wow64\\amd64"

    private const val ASSET = "cross86/cross86-$VERSION.tzst"
    private const val FEX_ARM64EC_DLL = "libarm64ecfex.dll"

    @JvmStatic
    fun isSelected(emulator: String?): Boolean = EMULATOR.equals(emulator, ignoreCase = true)

    /** Stage the packaged translator DLLs into the prefix's system32. */
    @JvmStatic
    fun install(context: Context, system32Dir: File): Boolean {
        val installed = SharedComponents.extractAndLink(
            context, "cross86-$VERSION", TarCompressorUtils.Type.ZSTD, ASSET, system32Dir, null,
        )
        if (!installed) Timber.tag(TAG).w("Could not install cross86 %s", VERSION)
        return installed
    }

    /**
     * Point the arm64ec loader at cross86 when the container selects it, and back at FEXCore when
     * it does not, so switching in the Emulation tab takes effect on the next launch.
     */
    @JvmStatic
    fun applyArm64ecModule(context: Context, container: Container?) {
        if (container == null) return
        val registryFile = File(wineDir(context, container), "system.reg")
        if (!registryFile.isFile) return
        applyArm64ecModule(registryFile, isSelected(container.emulator))
    }

    @JvmStatic
    @VisibleForTesting
    fun applyArm64ecModule(registryFile: File, selected: Boolean) {
        try {
            WineRegistryEditor(registryFile).use { editor ->
                val current = editor.getStringValue(ARM64EC_MODULE_KEY, null)
                when {
                    selected && !ARM64EC_DLL.equals(current, ignoreCase = true) ->
                        editor.setStringValue(ARM64EC_MODULE_KEY, null, ARM64EC_DLL)

                    !selected && current != null && !FEX_ARM64EC_DLL.equals(current, ignoreCase = true) ->
                        editor.setStringValue(ARM64EC_MODULE_KEY, null, FEX_ARM64EC_DLL)
                }
            }
        }
        catch (e: Exception) {
            Timber.tag(TAG).w(e, "Could not set the wow64 amd64 module")
        }
    }

    private fun wineDir(context: Context, container: Container): File {
        val upper = File(container.rootDir, ".wine")
        return if (container.isOverlay && File(upper, "system.reg").isFile) upper
        else File(ImageFs.find(context).wineprefix)
    }
}
