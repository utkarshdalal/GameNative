package app.gamenative.utils

import timber.log.Timber
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Gives the VC++ 2005 and 2008 OpenMP and MFC DLLs of a prefix their side-by-side assembly.
 *
 * A program built with those compilers names its runtime in its manifest, and the runtime DLLs
 * refuse to initialize (R6034) when they were not loaded through that assembly. Wine provides the
 * CRT and ATL assemblies itself, so only OpenMP and MFC are created here, from the native DLLs
 * that redistributable placement put into system32 and syswow64.
 *
 * ntdll accepts an assembly whose build and revision are at least the requested ones, so the
 * directory carries the version of the placed DLL.
 */
object VcSideBySide {
    private const val TAG = "VcSideBySide"
    private const val PUBLIC_KEY_TOKEN = "1fc8b3b9a1e18e3b"
    private const val TMP_SUFFIX = ".gnnew"

    private class Assembly(val name: String, val major: Int, val dlls: List<String>)

    private val ASSEMBLIES = listOf(
        Assembly("Microsoft.VC80.OpenMP", 8, listOf("vcomp.dll")),
        Assembly("Microsoft.VC80.MFC", 8, listOf("mfc80.dll", "mfc80u.dll", "mfcm80.dll", "mfcm80u.dll")),
        Assembly("Microsoft.VC90.OpenMP", 9, listOf("vcomp90.dll")),
        Assembly("Microsoft.VC90.MFC", 9, listOf("mfc90.dll", "mfc90u.dll", "mfcm90.dll", "mfcm90u.dll")),
    )

    private val SYSTEM_DIRS = listOf("system32", "syswow64")

    private val ARCHES = mapOf(
        PeVersionReader.MACHINE_I386 to "x86",
        PeVersionReader.MACHINE_AMD64 to "amd64",
    )

    private class NativeDll(val file: File, val version: Long)

    /**
     * @return the number of assemblies created or updated.
     */
    fun ensureInstalled(windowsDir: File): Int {
        val winsxs = File(windowsDir, "winsxs")
        var installed = 0
        for (assembly in ASSEMBLIES) {
            for ((arch, dlls) in nativeDlls(windowsDir, assembly)) {
                try {
                    if (install(winsxs, assembly, arch, dlls)) installed++
                } catch (e: Exception) {
                    Timber.tag(TAG).w(e, "Could not install ${assembly.name} for $arch")
                }
            }
        }
        return installed
    }

    /** Wine's builtin DLLs carry no version resource, so the major version check leaves them out. */
    private fun nativeDlls(windowsDir: File, assembly: Assembly): Map<String, List<NativeDll>> {
        val found = linkedMapOf<String, MutableList<NativeDll>>()
        for (dir in SYSTEM_DIRS) {
            for (name in assembly.dlls) {
                val file = File(File(windowsDir, dir), name)
                if (!file.isFile) continue
                val info = PeVersionReader.read(file) ?: continue
                val version = info.fileVersion ?: continue
                if (info.majorVersion != assembly.major) continue
                val arch = ARCHES[info.machine] ?: continue
                val dlls = found.getOrPut(arch) { mutableListOf() }
                if (dlls.none { it.file.name == name }) dlls += NativeDll(file, version)
            }
        }
        return found
    }

    private fun install(winsxs: File, assembly: Assembly, arch: String, dlls: List<NativeDll>): Boolean {
        val version = versionString(dlls.maxOf { it.version })
        val name = "${arch}_${assembly.name.lowercase(Locale.ROOT)}_${PUBLIC_KEY_TOKEN}_${version}_none_deadbeef"
        val dir = File(winsxs, name)
        var changed = false
        for (dll in dlls) {
            val destination = File(dir, dll.file.name)
            if (destination.isFile && destination.length() == dll.file.length()) continue
            publish(destination) { Files.copy(dll.file.toPath(), it.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            changed = true
        }
        // The manifest goes last: one that names a missing DLL breaks the program's whole activation context.
        val manifest = File(winsxs, "manifests/$name.manifest")
        val text = manifestText(assembly.name, version, arch, dlls.map { it.file.name })
        if (!manifest.isFile || manifest.readText() != text) {
            publish(manifest) { it.writeText(text) }
            changed = true
        }
        if (changed) Timber.tag(TAG).i("Installed $name (${dlls.joinToString { it.file.name }})")
        return changed
    }

    private fun publish(destination: File, write: (File) -> Unit) {
        val parent = destination.parentFile!!
        if (!parent.isDirectory && !parent.mkdirs()) throw java.io.IOException("Cannot create $parent")
        val temporary = File(parent, destination.name + TMP_SUFFIX)
        try {
            write(temporary)
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }

    internal fun manifestText(name: String, version: String, arch: String, dlls: List<String>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        append("<assembly xmlns=\"urn:schemas-microsoft-com:asm.v1\" manifestVersion=\"1.0\">\n")
        append("    <noInheritable/>\n")
        append("    <assemblyIdentity type=\"win32\" name=\"$name\" version=\"$version\" ")
        append("processorArchitecture=\"$arch\" publicKeyToken=\"$PUBLIC_KEY_TOKEN\"/>\n")
        for (dll in dlls) append("    <file name=\"$dll\"/>\n")
        append("</assembly>\n")
    }

    private fun versionString(version: Long): String =
        "${(version ushr 48) and 0xffff}.${(version ushr 32) and 0xffff}.${(version ushr 16) and 0xffff}.${version and 0xffff}"
}
