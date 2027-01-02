package app.gamenative.html5.profile

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class C3WorkerFileSavesTest {
    @get:Rule val tempFolder = TemporaryFolder()

    private fun mainJs(worker: String) =
        """const enableWorker=$worker;window["c3_runtimeInterface"]=new self.RuntimeInterface({useWorker:enableWorker,""" +
            """workerMainUrl:"workermain.js",engineScripts:["scripts/c3runtime.js"],exportType:"nwjs"})}};"""

    private fun runtimeJs(vararg aces: String) =
        "self.C3_GetObjectRefTable=function(){return[C3.Plugins.Sprite," +
            aces.joinToString(",") { "C3.Plugins.NodeWebkit.$it" } + "]};"

    @Test fun workerWithFileWrite_matches() {
        assertTrue(C3WorkerFileSaves.matches(mainJs("true"), runtimeJs("Acts.WriteFile", "Exps.ReadFile")))
    }

    @Test fun minifiedTrue_matches() {
        assertTrue(C3WorkerFileSaves.matches(mainJs("!0"), runtimeJs("Acts.WriteBinaryFile")))
    }

    @Test fun inlineUseWorkerOption_matches() {
        val main = """new self.RuntimeInterface({useWorker:true,workerMainUrl:"workermain.js"})"""
        assertTrue(C3WorkerFileSaves.matches(main, runtimeJs("Acts.AppendFile")))
    }

    @Test fun workerOff_doesNotMatch() {
        assertFalse(C3WorkerFileSaves.matches(mainJs("false"), runtimeJs("Acts.WriteFile")))
    }

    @Test fun workerWithoutFileWrite_doesNotMatch() {
        val runtime = runtimeJs("Acts.OpenBrowser", "Cnds.OnBinaryFileWritten", "Cnds.OnFileSystemError")
        assertFalse(C3WorkerFileSaves.matches(mainJs("true"), runtime))
    }

    @Test fun missingScript_doesNotMatch() {
        assertFalse(C3WorkerFileSaves.matches(null, runtimeJs("Acts.WriteFile")))
        assertFalse(C3WorkerFileSaves.matches(mainJs("true"), null))
    }

    @Test fun directoryWebRoot_isScanned() {
        val install = tempFolder.newFolder("dirGame")
        File(install, "Scripts").mkdirs()
        File(install, "Scripts/main.js").writeText(mainJs("true"))
        File(install, "Scripts/c3runtime.js").writeText(runtimeJs("Acts.WriteFile"))
        assertTrue(C3WorkerFileSaves.appliesTo(install.absolutePath, ""))
    }

    @Test fun directoryWebRoot_workerOff_isNotApplied() {
        val install = tempFolder.newFolder("dirGameOff")
        File(install, "scripts").mkdirs()
        File(install, "scripts/main.js").writeText(mainJs("false"))
        File(install, "scripts/c3runtime.js").writeText(runtimeJs("Acts.WriteFile"))
        assertFalse(C3WorkerFileSaves.appliesTo(install.absolutePath, ""))
    }

    @Test fun zipWebRoot_isScanned() {
        val install = tempFolder.newFolder("zipGame")
        ZipOutputStream(File(install, "package.nw").outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("scripts/main.js"))
            zip.write(mainJs("true").toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("scripts/c3runtime.js"))
            zip.write(runtimeJs("Acts.WriteFile").toByteArray())
            zip.closeEntry()
        }
        assertTrue(C3WorkerFileSaves.appliesTo(install.absolutePath, "zip:package.nw"))
    }

    @Test fun missingInstall_isNotApplied() {
        val missing = File(tempFolder.root, "nope").absolutePath
        assertFalse(C3WorkerFileSaves.appliesTo(missing, ""))
        assertFalse(C3WorkerFileSaves.appliesTo(missing, "zip:package.nw"))
    }

    @Test fun overrides_turnOnWorkerShimAndOpfsMirror() {
        val merged = ProfileRegistry.applyOverrides(
            EngineProfile(engine = EnginePackId.C3, workerShim = false),
            C3WorkerFileSaves.overrides,
        )
        assertTrue(merged.workerShim)
        assertEquals("opfs-mirror", merged.saves?.sync?.mechanism)
        assertEquals("file://", merged.saves?.sync?.pcOrigin)
        val patch = merged.patches.single() as Patch.ResponseBodyReplace
        assertEquals("exportType:\"html5\"", patch.find)
        assertEquals("exportType:\"nwjs\"", patch.replace)
    }
}
