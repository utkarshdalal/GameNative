package app.gamenative.utils

import com.winlator.core.WineRegistryEditor
import java.io.File
import timber.log.Timber

/**
 * wineboot derives the Windows computer name from the hostname on every prefix boot. The DNS shim
 * reports the device's routable address as the hostname, so the name was the first octet of the
 * current address: "192" on one network, "10" on another, "LOCALHOST" with none. Software that
 * ties a licence to the computer name reads each change as a new machine. Denuvo deletes its
 * offline licence when the name changes, which leaves the game unable to start until it reaches
 * its servers again.
 *
 * Wine's UseDnsComputerName option turns that derivation off, so a prefix keeps the computer name
 * stored in its system.reg. The DNS host name still follows the network.
 */
object WineComputerName {
    internal const val NETWORK_KEY = "Software\\Wine\\Network"
    internal const val USE_DNS_COMPUTER_NAME = "UseDnsComputerName"
    internal const val COMPUTER_NAME = "ComputerName"

    /**
     * Where system.reg can hold the name. In a prefix created by Wine 10 or later CurrentControlSet
     * is a link to ControlSet001, and the file has the key under the latter.
     */
    internal val COMPUTER_NAME_KEYS = listOf(
        "System\\CurrentControlSet\\Control\\ComputerName\\ComputerName",
        "System\\ControlSet001\\Control\\ComputerName\\ComputerName",
    )

    /** The key of [editor]'s file that holds a name, or null when none does. */
    private fun nameKey(editor: WineRegistryEditor): String? =
        COMPUTER_NAME_KEYS.firstOrNull { !editor.getStringValue(it, COMPUTER_NAME, null).isNullOrEmpty() }

    /** The computer name stored in [systemRegFile], or null when it has none. */
    fun storedName(systemRegFile: File): String? {
        if (!systemRegFile.isFile) return null
        return try {
            WineRegistryEditor(systemRegFile).use { editor ->
                nameKey(editor)?.let { editor.getStringValue(it, COMPUTER_NAME, null) }
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to read the computer name from ${systemRegFile.path}")
            null
        }
    }

    /**
     * Makes the prefix keep one computer name.
     *
     * system.reg is replaced from a template when a container's Wine version, variant or image
     * changes, which would swap the stored name for the template's. [previousName] is the name
     * read before that could happen, and is put back when it no longer matches.
     *
     * With the option off wineboot never writes a name, so it is only turned off once the prefix
     * has one. A prefix without a name gets it from its next boot and keeps it from the launch
     * after. An option value that is already present is left as it is.
     */
    fun keepStoredName(userRegFile: File, systemRegFile: File, previousName: String?) {
        if (!userRegFile.isFile || !systemRegFile.isFile) return
        try {
            val name = WineRegistryEditor(systemRegFile).use { editor ->
                val key = nameKey(editor)
                val current = key?.let { editor.getStringValue(it, COMPUTER_NAME, null) }
                if (previousName.isNullOrEmpty() || previousName == current) return@use current
                // Without a name in the file, Wine follows the CurrentControlSet link when it loads the key.
                editor.setStringValue(key ?: COMPUTER_NAME_KEYS.first(), COMPUTER_NAME, previousName)
                previousName
            }
            if (name == null) return
            WineRegistryEditor(userRegFile).use { editor ->
                if (editor.getStringValue(NETWORK_KEY, USE_DNS_COMPUTER_NAME, null) == null) {
                    editor.setStringValue(NETWORK_KEY, USE_DNS_COMPUTER_NAME, "N")
                }
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to keep the computer name of ${systemRegFile.parent}")
        }
    }
}
