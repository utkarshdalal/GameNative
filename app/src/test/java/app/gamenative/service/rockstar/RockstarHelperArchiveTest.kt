package app.gamenative.service.rockstar

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class RockstarHelperArchiveTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun detectsInstalledRockstarMetadataButNotUnrelatedFiles() {
        val game = temporary.newFolder()
        assertFalse(RockstarHelperArchive.usesRockstar(game))
        File(game, "title.rgl").writeText("wrong")
        assertFalse(RockstarHelperArchive.usesRockstar(game))
        File(game, "title.rgl").writeText("RGLM")
        assertTrue(RockstarHelperArchive.usesRockstar(game))
        File(game, "title.rgl").delete()
        File(game, "SocialClub.dll").writeBytes(byteArrayOf(77, 90))
        assertTrue(RockstarHelperArchive.usesRockstar(game))
    }

    @Test fun extractsArchiveOnceAndAgainWhenAFileIsMissing() {
        val files = temporary.newFolder()
        val bytes = rockstarTestArchive()
        var opens = 0
        val open = { opens++; bytes.inputStream() }
        val destination = RockstarHelperArchive.ensureExtracted(files, open)
        assertTrue(RockstarHelperArchive.isReady(files))
        assertEquals(10, destination.listFiles()!!.size)
        RockstarHelperArchive.ensureExtracted(files, open)
        assertEquals(1, opens)
        File(destination, "rgscstub.exe").writeText("edited by hand")
        RockstarHelperArchive.ensureExtracted(files, open)
        assertEquals(1, opens)
        assertEquals("edited by hand", File(destination, "rgscstub.exe").readText())
        File(destination, "rgscstub.exe").delete()
        assertFalse(RockstarHelperArchive.isReady(files))
        RockstarHelperArchive.ensureExtracted(files, open)
        assertEquals(2, opens)
        assertTrue(RockstarHelperArchive.isReady(files))
    }

    @Test fun signInScriptIsFilledFromTheArchiveTemplate() {
        val files = temporary.newFolder()
        assertThrows(IllegalStateException::class.java) { RockstarSignInShim.script(files, "rdr2", "gn") }
        RockstarHelperArchive.ensureExtracted(files) { rockstarTestArchive().inputStream() }
        val script = RockstarSignInShim.script(files, "rdr2", "gn", "DEVICE")
        assertTrue(script.startsWith("bridge=gn title=rdr2 fp={"))
        assertTrue(script.contains("\"device_name\":\"DEVICE\""))
    }

    @Test fun fallsBackToTheNewestCompleteOlderHelper() {
        val files = temporary.newFolder()
        assertNull(RockstarHelperArchive.installedDirectory(files))
        val current = RockstarHelperArchive.ensureExtracted(files) { rockstarTestArchive().inputStream() }
        val older = File(current.parentFile, "rgschost-20000101")
        assertTrue(current.renameTo(older))
        val incomplete = File(current.parentFile, "rgschost-20000102").apply { mkdirs() }
        File(incomplete, "rgscstub.exe").writeText("partial")
        assertFalse(RockstarHelperArchive.isReady(files))
        assertEquals(older, RockstarHelperArchive.installedDirectory(files))
        RockstarHelperArchive.ensureExtracted(files) { rockstarTestArchive().inputStream() }
        assertEquals(RockstarHelperArchive.directory(files), RockstarHelperArchive.installedDirectory(files))
    }

    @Test fun picksTheNewestOlderHelperByDateAndSameDayBuild() {
        val files = temporary.newFolder()
        val current = RockstarHelperArchive.ensureExtracted(files) { rockstarTestArchive().inputStream() }
        val root = current.parentFile!!
        fun copy(name: String) = File(root, name).also { current.copyRecursively(it) }
        copy("rgschost-20000101")
        copy("rgschost-20000101.9")
        val newest = copy("rgschost-20000101.10")
        copy("backup-rgschost-20991231")
        copy("rgschost-20991231-backup")
        current.deleteRecursively()
        assertEquals(newest, RockstarHelperArchive.installedDirectory(files))
        assertEquals(20000101L to 0L, RockstarHelperArchive.versionOrder("rgschost-20000101"))
        assertEquals(20000101L to 1L, RockstarHelperArchive.versionOrder("rgschost-20000101.1"))
        assertNull(RockstarHelperArchive.versionOrder("rgschost-20991231-backup"))
    }

    @Test fun installsDownloadedArchive() {
        val files = temporary.newFolder()
        val archive = temporary.newFile().apply { writeBytes(rockstarTestArchive()) }
        RockstarHelperArchive.install(archive, files)
        assertTrue(RockstarHelperArchive.isReady(files))
    }

    @Test fun writesEntriesByNameOnlyAndFailsOnAnIncompleteArchive() {
        val bytes = ByteArrayOutputStream()
        ZstdCompressorOutputStream(bytes).use { zstd ->
            TarArchiveOutputStream(zstd).use { tar ->
                tar.putArchiveEntry(TarArchiveEntry("../outside").apply { size = 1 })
                tar.write(byteArrayOf(1))
                tar.closeArchiveEntry()
            }
        }
        val files = temporary.newFolder()
        assertThrows(IllegalStateException::class.java) {
            RockstarHelperArchive.ensureExtracted(files) { ByteArrayInputStream(bytes.toByteArray()) }
        }
        assertFalse(RockstarHelperArchive.isReady(files))
        assertFalse(File(files, "outside").exists())
    }

    @Test fun usesTheVersionTheServerNamed() {
        val files = temporary.newFolder()
        File(files, "helper-versions.json").writeText(
            """{"rgschost":{"releases":[{"version":"20990101","sha256":"${"a".repeat(64)}"}],"socialClubVerified":"2.4.0.400"}}""",
        )
        assertEquals("20990101", RockstarHelperArchive.version(files))
        assertEquals("2.4.0.400", RockstarHelperArchive.socialClubVerified(files))
        val destination = RockstarHelperArchive.ensureExtracted(files) { rockstarTestArchive().inputStream() }
        assertEquals("rgschost-20990101", destination.name)
        assertEquals(destination, RockstarHelperArchive.installedDirectory(files))
    }

    @Test fun aWithdrawnVersionIsNotUsedWhileTheCompiledOneIsThere() {
        val files = temporary.newFolder()
        assertEquals(RockstarHelperArchive.VERSION, RockstarHelperArchive.version(files))
        val compiled = RockstarHelperArchive.ensureExtracted(files) { rockstarTestArchive().inputStream() }
        compiled.copyRecursively(File(compiled.parentFile, "rgschost-20990101"))
        assertEquals(compiled, RockstarHelperArchive.installedDirectory(files))
    }
}
