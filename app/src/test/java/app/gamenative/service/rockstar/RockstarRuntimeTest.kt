package app.gamenative.service.rockstar

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RockstarRuntimeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val signature = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)

    private fun selfExtractor(): File = File(temporary.newFolder(), "Social-Club-Setup.exe").apply {
        writeBytes(ByteArray(1000) { 1 } + signature + ByteArray(50) + signature + ByteArray(20))
    }

    @Test fun findsEveryArchiveSignature() {
        assertEquals(listOf(1000L, 1056L), RockstarRuntime.signatureOffsets(selfExtractor()))
    }

    @Test fun installsFromTheFirstOffsetThatHoldsAnArchive() {
        val prefix = temporary.newFolder()
        val tried = ArrayList<Long>()
        val extractor = RockstarRuntime.Extractor { _, offset, stage, onProgress ->
            tried.add(offset)
            if (offset != 1056L) return@Extractor false
            File(stage, "socialclub.dll").writeText("MZ-sdk")
            File(stage, "locales").mkdirs()
            File(stage, "locales/en-US.pak").writeText("pak")
            onProgress(1f); true
        }
        RockstarRuntime.install(selfExtractor(), prefix, extractor)
        assertEquals(listOf(1000L, 1056L), tried)
        assertTrue(RockstarRuntime.isInstalled(prefix))
        assertEquals("pak", File(RockstarRuntime.socialClubDir(prefix), "locales/en-US.pak").readText())
        assertFalse(File(prefix, "Program Files/Rockstar Games/Social Club.installing").exists())
    }

    @Test fun refusesAnArchiveWithoutTheRuntime() {
        val prefix = temporary.newFolder()
        val extractor = RockstarRuntime.Extractor { _, _, stage, _ -> File(stage, "readme.txt").writeText("hi"); true }
        assertThrows(IllegalStateException::class.java) { RockstarRuntime.install(selfExtractor(), prefix, extractor) }
        assertFalse(RockstarRuntime.isInstalled(prefix))
        val game = temporary.newFolder()
        assertEquals(null, RockstarRuntime.installer(game))
    }

    private fun library(build: Int) =
        "MZ".toByteArray() + ByteArray(40) +
            byteArrayOf(0xBD.toByte(), 0x04, 0xEF.toByte(), 0xFE.toByte(), 0, 0, 1, 0, 4, 0, 2, 0) +
            byteArrayOf((build and 0xFF).toByte(), (build shr 8).toByte(), 0, 0) + ByteArray(16)

    private fun shipping(build: Int) = RockstarRuntime.Extractor { _, _, stage, _ ->
        File(stage, "socialclub.dll").writeBytes(library(build))
        File(stage, "from.txt").writeText("installer")
        true
    }

    private fun prefix(home: File, name: String) = File(home, "$name/.wine/drive_c").apply { mkdirs() }

    @Test fun readsTheLibraryVersion() {
        val file = File(temporary.newFolder(), "socialclub.dll").apply { writeBytes(library(319)) }
        assertEquals(listOf(2, 4, 0, 319), RockstarRuntime.libraryVersion(file))
        file.writeText("MZ-sdk")
        assertEquals(null, RockstarRuntime.libraryVersion(file))
    }

    @Test fun aNewPrefixGetsAVerifiedRuntimeWhenTheGameShipsALaterOne() {
        val home = temporary.newFolder()
        for ((name, build) in listOf("xuser-STEAM_1" to 302, "xuser-STEAM_2" to 319, "xuser-STEAM_3" to 320)) {
            val dir = RockstarRuntime.socialClubDir(prefix(home, name)).apply { mkdirs() }
            File(dir, "socialclub.dll").writeBytes(library(build))
            File(dir, "from.txt").writeText(name)
        }
        val fresh = prefix(home, "xuser-STEAM_4")
        RockstarRuntime.install(selfExtractor(), fresh, shipping(320), "2.4.0.319")
        assertEquals("xuser-STEAM_2", File(RockstarRuntime.socialClubDir(fresh), "from.txt").readText())
        assertEquals(listOf(2, 4, 0, 319), RockstarRuntime.libraryVersion(File(RockstarRuntime.socialClubDir(fresh), "socialclub.dll")))
        assertFalse(File(fresh, "Program Files/Rockstar Games/Social Club.installing").exists())
    }

    @Test fun theShippedRuntimeIsInstalledWhenVerifiedOrWhenNoOtherPrefixHasOne() {
        val home = temporary.newFolder()
        val other = RockstarRuntime.socialClubDir(prefix(home, "xuser-STEAM_1")).apply { mkdirs() }
        File(other, "socialclub.dll").writeBytes(library(302))
        val verified = prefix(home, "xuser-STEAM_2")
        RockstarRuntime.install(selfExtractor(), verified, shipping(319), "2.4.0.319")
        assertEquals("installer", File(RockstarRuntime.socialClubDir(verified), "from.txt").readText())
        val unknownLimit = prefix(home, "xuser-STEAM_3")
        RockstarRuntime.install(selfExtractor(), unknownLimit, shipping(320))
        assertEquals("installer", File(RockstarRuntime.socialClubDir(unknownLimit), "from.txt").readText())
        val alone = prefix(temporary.newFolder(), "xuser-STEAM_1")
        RockstarRuntime.install(selfExtractor(), alone, shipping(320), "2.4.0.319")
        assertEquals("installer", File(RockstarRuntime.socialClubDir(alone), "from.txt").readText())
    }
}
