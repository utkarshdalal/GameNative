package app.gamenative.workshop

import `in`.dragonbra.javasteam.types.KeyValue
import app.gamenative.data.GameSource
import app.gamenative.utils.FakeDataStore
import app.gamenative.utils.PrefManagerTestScope
import app.gamenative.utils.installFakePrefManager
import app.gamenative.workshop.compatibility.WorkshopCompatibilityOverride
import app.gamenative.workshop.compatibility.WorkshopCompatibilityRegistry
import app.gamenative.workshop.compatibility.WorkshopExposureMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory

class WorkshopManagerTest {

    private lateinit var tempDir: File
    private lateinit var workshopContentDir: File

    // configureModSymlinks reads PrefManager.launchBionicSteam as a default argument.
    private lateinit var prefs: PrefManagerTestScope

    @Before
    fun setUp() {
        prefs = installFakePrefManager(FakeDataStore())
        tempDir = createTempDirectory("workshop_test").toFile()
        workshopContentDir = File(tempDir, "workshop/content/480")
        workshopContentDir.mkdirs()
    }

    @After
    fun tearDown() {
        prefs.close()
        tempDir.deleteRecursively()
    }

    // ── Helper ──────────────────────────────────────────────────────────

    private fun makeItem(
        id: Long,
        timeUpdated: Long = 1000L,
        fileUrl: String = "https://example.com/file.bin",
        manifestId: Long = 0L,
        title: String = "Item $id",
        appId: Int = 480,
    ) = WorkshopItem(
        publishedFileId = id,
        appId = appId,
        title = title,
        fileSizeBytes = 1024,
        manifestId = manifestId,
        timeUpdated = timeUpdated,
        fileUrl = fileUrl,
    )

    private fun markerFile(itemId: Long): File =
        File(WorkshopManager.itemStateDir(File(workshopContentDir, itemId.toString())), "workshop_complete")

    private fun markComplete(itemId: Long, timestamp: Long = 1000L) {
        File(workshopContentDir, itemId.toString()).mkdirs()
        markerFile(itemId).apply { parentFile?.mkdirs() }.writeText(timestamp.toString())
    }

    private fun addContent(itemId: Long, fileName: String = "data.bin") {
        val dir = File(workshopContentDir, itemId.toString()).apply { mkdirs() }
        val file = File(dir, fileName)
        file.parentFile?.mkdirs()
        file.writeText("content")
    }

    private fun writeZipPayload(file: File, entryName: String = "inside.txt") {
        file.parentFile?.mkdirs()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(entryName))
            zip.write("content".toByteArray())
            zip.closeEntry()
        }
    }

    private fun useSteamWorkshopContentDir(appId: Int = 331470) {
        workshopContentDir = File(
            tempDir,
            "Steam/steamapps/workshop/content/$appId",
        ).apply { mkdirs() }
    }

    private fun makeRenPyGameRoot(): File {
        val gameRootDir = File(tempDir, "renpy_game").apply { mkdirs() }
        File(gameRootDir, "renpy").mkdirs()
        val gameDir = File(gameRootDir, "game").apply { mkdirs() }
        File(gameDir, "script.rpyc").writeText("compiled")
        File(gameRootDir, "steam_api.dll").writeText("dll")
        return gameRootDir
    }

    private fun metadataOnlyWorkshopOverride() = WorkshopCompatibilityOverride(
        exposureMode = WorkshopExposureMode.METADATA_ONLY,
        ignoreManualModPath = true,
        cleanupNestedSteamSettingsArtifacts = true,
    )

    // ── parseEnabledIds ─────────────────────────────────────────────────

    @Test
    fun parseEnabledIds_nullInput_returnsEmptySet() {
        assertEquals(emptySet<Long>(), WorkshopManager.parseEnabledIds(null))
    }

    @Test
    fun parseEnabledIds_emptyString_returnsEmptySet() {
        assertEquals(emptySet<Long>(), WorkshopManager.parseEnabledIds(""))
    }

    @Test
    fun parseEnabledIds_singleId_returnsSetWithOneElement() {
        assertEquals(setOf(12345L), WorkshopManager.parseEnabledIds("12345"))
    }

    @Test
    fun parseEnabledIds_multipleIds_returnsCorrectSet() {
        assertEquals(
            setOf(100L, 200L, 300L),
            WorkshopManager.parseEnabledIds("100,200,300"),
        )
    }

    @Test
    fun parseEnabledIds_whitespace_isTrimmed() {
        assertEquals(
            setOf(100L, 200L, 300L),
            WorkshopManager.parseEnabledIds(" 100 , 200 , 300 "),
        )
    }

    @Test
    fun parseEnabledIds_malformedEntries_areSkipped() {
        assertEquals(
            setOf(100L, 300L),
            WorkshopManager.parseEnabledIds("100,abc,300,"),
        )
    }

    // ── cleanupUnsubscribedItems ────────────────────────────────────────

    @Test
    fun cleanup_removesUnsubscribedDirs() {
        addContent(111)
        addContent(222)
        addContent(333)

        val subscribed = listOf(makeItem(111), makeItem(333))
        WorkshopManager.cleanupUnsubscribedItems(subscribed, workshopContentDir)

        assertTrue(File(workshopContentDir, "111").exists())
        assertFalse(File(workshopContentDir, "222").exists())
        assertTrue(File(workshopContentDir, "333").exists())
    }

    @Test
    fun cleanup_removesPartialSiblingOfUnsubscribed() {
        addContent(111)
        File(workshopContentDir, "111.partial").mkdirs()
        addContent(222)

        val subscribed = listOf(makeItem(222))
        WorkshopManager.cleanupUnsubscribedItems(subscribed, workshopContentDir)

        assertFalse(File(workshopContentDir, "111").exists())
        assertFalse(File(workshopContentDir, "111.partial").exists())
        assertTrue(File(workshopContentDir, "222").exists())
    }

    @Test
    fun cleanup_ignoresNonnumericDirs() {
        addContent(111)
        File(workshopContentDir, "metadata").mkdirs()

        WorkshopManager.cleanupUnsubscribedItems(emptyList(), workshopContentDir)

        // Non-numeric dirs are never touched
        assertTrue(File(workshopContentDir, "metadata").exists())
        // Numeric dir removed because it's not subscribed
        assertFalse(File(workshopContentDir, "111").exists())
    }

    @Test
    fun cleanup_nonexistentDir_doesNotThrow() {
        val missingDir = File(tempDir, "does_not_exist")
        // Should return without error
        WorkshopManager.cleanupUnsubscribedItems(emptyList(), missingDir)
    }

    // ── getItemsNeedingSync ─────────────────────────────────────────────

    @Test
    fun sync_itemWithNoMarker_needsSync() {
        addContent(111)
        val items = listOf(makeItem(111))

        val result = WorkshopManager.getItemsNeedingSync(items, workshopContentDir)

        assertEquals(listOf(makeItem(111)), result)
    }

    @Test
    fun sync_itemWithMarker_isUpToDate() {
        addContent(111)
        markComplete(111, timestamp = 1000L)
        val items = listOf(makeItem(111, timeUpdated = 1000L))

        val result = WorkshopManager.getItemsNeedingSync(items, workshopContentDir)

        assertTrue(result.isEmpty())
    }

    @Test
    fun sync_itemWithStaleMarker_needsSync() {
        addContent(111)
        markComplete(111, timestamp = 1000L)
        val items = listOf(makeItem(111, timeUpdated = 2000L))

        val result = WorkshopManager.getItemsNeedingSync(items, workshopContentDir)

        assertEquals(1, result.size)
        assertEquals(111L, result[0].publishedFileId)
    }

    @Test
    fun sync_unavailableItem_isSkipped() {
        val items = listOf(makeItem(111, fileUrl = "", manifestId = 0L))

        val result = WorkshopManager.getItemsNeedingSync(items, workshopContentDir)

        assertTrue(result.isEmpty())
    }

    @Test
    fun sync_manifestOnlyItem_needsSync() {
        val items = listOf(makeItem(111, fileUrl = "", manifestId = 999L))

        val result = WorkshopManager.getItemsNeedingSync(items, workshopContentDir)

        assertEquals(1, result.size)
    }

    @Test
    fun sync_partialWithMarker_cleansUpAndIsUpToDate() {
        addContent(111)
        markComplete(111, timestamp = 1000L)
        File(workshopContentDir, "111.partial").mkdirs()
        // When both marker and .partial exist, code cleans up .partial
        // and considers the item up-to-date (no re-download needed).
        val items = listOf(makeItem(111, timeUpdated = 1000L))

        val result = WorkshopManager.getItemsNeedingSync(items, workshopContentDir)

        assertTrue(result.isEmpty())
        assertFalse(File(workshopContentDir, "111.partial").exists())
    }

    @Test
    fun sync_partialDirWithoutMarker_needsSync() {
        File(workshopContentDir, "111.partial").mkdirs()
        val items = listOf(makeItem(111))

        val result = WorkshopManager.getItemsNeedingSync(items, workshopContentDir)

        assertEquals(1, result.size)
    }

    @Test
    fun sync_nonexistentContentDir_returnsAllDownloadable() {
        val missingDir = File(tempDir, "does_not_exist")
        val items = listOf(makeItem(111), makeItem(222))

        val result = WorkshopManager.getItemsNeedingSync(items, missingDir)

        assertEquals(2, result.size)
    }

    // ── updateMarkerTimestamps ──────────────────────────────────────────

    @Test
    fun updateMarker_writesTimestampWhenDifferent() {
        addContent(111)
        markComplete(111, timestamp = 1000L)
        val items = listOf(makeItem(111, timeUpdated = 2000L))

        WorkshopManager.updateMarkerTimestamps(items, workshopContentDir)

        assertEquals("2000", markerFile(111).readText().trim())
    }

    @Test
    fun updateMarker_skipsWhenAlreadyCurrent() {
        addContent(111)
        markComplete(111, timestamp = 1000L)
        val items = listOf(makeItem(111, timeUpdated = 1000L))

        WorkshopManager.updateMarkerTimestamps(items, workshopContentDir)

        assertEquals("1000", markerFile(111).readText().trim())
    }

    @Test
    fun updateMarker_skipsMissingDir() {
        // No directory created for item 111
        val items = listOf(makeItem(111, timeUpdated = 2000L))

        // Should not throw
        WorkshopManager.updateMarkerTimestamps(items, workshopContentDir)

        assertFalse(File(workshopContentDir, "111").exists())
    }

    @Test
    fun updateMarker_skipsZeroTimestamp() {
        addContent(111)
        markComplete(111, timestamp = 1000L)
        val items = listOf(makeItem(111, timeUpdated = 0L))

        WorkshopManager.updateMarkerTimestamps(items, workshopContentDir)

        // Should remain unchanged
        assertEquals("1000", markerFile(111).readText().trim())
    }

    @Test
    fun updateMarker_writesWhenMarkerHasNoTimestamp() {
        markComplete(111)
        markerFile(111).writeText("")
        val items = listOf(makeItem(111, timeUpdated = 5000L))

        WorkshopManager.updateMarkerTimestamps(items, workshopContentDir)

        assertEquals("5000", markerFile(111).readText().trim())
    }

    @Test
    fun writeAppWorkshopManifest_recordsCompletedItemsAndKeepsClientKeys() {
        addContent(111, "character.json")
        markComplete(111, timestamp = 1796212473L)
        val acf = File(tempDir, "workshop/appworkshop_480.acf")
        acf.writeText(
            """
            "AppWorkshop"
            {
                "appid"		"480"
                "TimeLastAppRan"		"1797870761"
                "WorkshopItemsInstalled"
                {
                    "999"
                    {
                        "size"		"1"
                    }
                }
            }
            """.trimIndent(),
        )

        WorkshopManager.writeAppWorkshopManifest(
            appId = 480,
            items = listOf(makeItem(111, manifestId = 2262709538937368284L)),
            workshopContentDir = workshopContentDir,
            now = 1797870000L,
        )

        val root = KeyValue.loadFromString(acf.readText())!!
        assertEquals("1797870761", root["TimeLastAppRan"].value)
        assertEquals("0", root["NeedsDownload"].value)
        assertEquals("7", root["SizeOnDisk"].value)
        val installed = root["WorkshopItemsInstalled"]
        assertEquals(listOf("111"), installed.children.map { it.name })
        assertEquals("1796212473", installed["111"]["timeupdated"].value)
        assertEquals("2262709538937368284", installed["111"]["manifest"].value)
        assertEquals("1797870000", root["WorkshopItemDetails"]["111"]["timetouched"].value)
    }

    @Test
    fun migrateLegacyItemState_movesBookkeepingOutOfItemDir() {
        addContent(111, "character.json")
        val itemDir = File(workshopContentDir, "111")
        File(itemDir, ".workshop_complete").writeText("1000")
        File(itemDir, ".zip_extracted").createNewFile()
        File(itemDir, "preview.jpg").writeText("img")
        File(itemDir, ".DepotDownloader").mkdirs()

        WorkshopManager.migrateLegacyItemState(workshopContentDir)

        assertEquals(listOf("character.json"), itemDir.list()!!.toList())
        val stateDir = WorkshopManager.itemStateDir(itemDir)
        assertEquals(File(tempDir, "workshop/gamenative/480/111").canonicalPath, stateDir.canonicalPath)
        assertEquals("1000", File(stateDir, "workshop_complete").readText())
        assertTrue(File(stateDir, "zip_extracted").exists())
        assertTrue(File(stateDir, "preview.jpg").exists())
        assertTrue(WorkshopManager.getItemsNeedingSync(listOf(makeItem(111)), workshopContentDir).isEmpty())
    }

    // ── configureModSymlinks: deselected mod cleanup ────────────────────

    @Test
    fun configureSymlinks_removesDeselectedMods() {
        // Create 3 mod dirs with actual content
        addContent(111)
        addContent(222)
        addContent(333)

        // Only items 111 and 333 are "enabled"
        val items = listOf(makeItem(111), makeItem(333))

        // gameRootDir just needs to exist; the method checks workshopContentDir
        val gameRootDir = File(tempDir, "game").apply { mkdirs() }
        WorkshopManager.configureModSymlinks(
            gameRootDir = gameRootDir,
            workshopContentDir = workshopContentDir,
            items = items,
        )

        assertTrue(File(workshopContentDir, "111").exists())
        assertFalse(File(workshopContentDir, "222").exists())
        assertTrue(File(workshopContentDir, "333").exists())
    }

    @Test
    fun configureSymlinks_removesPartialOfDeselected() {
        addContent(111)
        File(workshopContentDir, "111.partial").mkdirs()

        val gameRootDir = File(tempDir, "game").apply { mkdirs() }
        WorkshopManager.configureModSymlinks(
            gameRootDir = gameRootDir,
            workshopContentDir = workshopContentDir,
            items = listOf(makeItem(222)),
        )

        assertFalse(File(workshopContentDir, "111").exists())
        assertFalse(File(workshopContentDir, "111.partial").exists())
    }

    @Test
    fun configureSymlinks_noItems_skipsDeselectionCleanup() {
        addContent(111)

        val gameRootDir = File(tempDir, "game").apply { mkdirs() }
        WorkshopManager.configureModSymlinks(
            gameRootDir = gameRootDir,
            workshopContentDir = workshopContentDir,
            items = emptyList(),
        )

        // Empty items list → enabledIdSet is null → no deletion
        assertTrue(File(workshopContentDir, "111").exists())
    }

    @Test
    fun configureSymlinks_nonexistentContentDir_doesNotThrow() {
        val missingDir = File(tempDir, "missing")
        val gameRootDir = File(tempDir, "game").apply { mkdirs() }

        WorkshopManager.configureModSymlinks(
            gameRootDir = gameRootDir,
            workshopContentDir = missingDir,
            items = listOf(makeItem(111)),
        )
    }

    // Workshop compatibility overrides

    @Test
    fun workshopCompatibilityRegistry_everlastingSummerUsesMetadataOnlyOverride() {
        val override = WorkshopCompatibilityRegistry.get(GameSource.STEAM, "331470")

        assertEquals(WorkshopExposureMode.METADATA_ONLY, override?.exposureMode)
        assertTrue(override?.ignoreManualModPath == true)
        assertTrue(override?.cleanupNestedSteamSettingsArtifacts == true)
        assertEquals(null, WorkshopCompatibilityRegistry.get(GameSource.STEAM, "12345"))
    }

    @Test
    fun configureSymlinks_metadataOnlyOverrideUsesModsJsonOnly() {
        useSteamWorkshopContentDir()
        addContent(111, "extra_resources/extra_map.rpyc")
        val gameRootDir = makeRenPyGameRoot()
        File(gameRootDir, "game/mods").mkdirs()
        val winePrefix = File(tempDir, "wine").apply { mkdirs() }.absolutePath

        WorkshopManager.configureModSymlinks(
            gameRootDir = gameRootDir,
            workshopContentDir = workshopContentDir,
            items = listOf(makeItem(111)),
            winePrefix = winePrefix,
            gameName = "RenPy Game",
            compatibilityOverride = metadataOnlyWorkshopOverride(),
        )

        val settingsDir = File(gameRootDir, "steam_settings")
        val modsJson = File(settingsDir, "mods.json")
        assertTrue(modsJson.isFile)
        assertTrue(modsJson.readText().contains("\"111\""))
        assertFalse(File(settingsDir, "mods").exists())
        assertFalse(File(gameRootDir, "game/mods/111").exists())
    }

    @Test
    fun configureSymlinks_metadataOnlyOverrideIgnoresManualGameModPath() {
        useSteamWorkshopContentDir()
        addContent(111)
        val gameRootDir = makeRenPyGameRoot()
        val manualModsDir = File(gameRootDir, "game/mods").apply { mkdirs() }
        val winePrefix = File(tempDir, "wine").apply { mkdirs() }.absolutePath

        WorkshopManager.configureModSymlinks(
            gameRootDir = gameRootDir,
            workshopContentDir = workshopContentDir,
            items = listOf(makeItem(111)),
            winePrefix = winePrefix,
            gameName = "RenPy Game",
            workshopModPath = manualModsDir.absolutePath,
            compatibilityOverride = metadataOnlyWorkshopOverride(),
        )

        val modsJson = File(gameRootDir, "steam_settings/mods.json")
        assertTrue(modsJson.isFile)
        assertTrue(modsJson.readText().contains("\"111\""))
        assertFalse(File(gameRootDir, "steam_settings/mods").exists())
        assertFalse(File(manualModsDir, "111").exists())
    }

    @Test
    fun configureSymlinks_withoutOverrideKeepsDefaultWorkshopBehavior() {
        useSteamWorkshopContentDir()
        addContent(111)
        val gameRootDir = makeRenPyGameRoot()

        WorkshopManager.configureModSymlinks(
            gameRootDir = gameRootDir,
            workshopContentDir = workshopContentDir,
            items = listOf(makeItem(111)),
            gameName = "RenPy Game",
        )

        assertTrue(File(gameRootDir, "steam_settings/mods").isDirectory)
    }

    // getWorkshopContentDir

    @Test
    fun getWorkshopContentDir_buildsCorrectPath() {
        val dir = WorkshopManager.getWorkshopContentDir("/home/xuser/.wine", 480)
        val expected = File(
            "/home/xuser/.wine",
            "drive_c/Program Files (x86)/Steam/steamapps/workshop/content/480",
        )
        assertEquals(expected, dir)
    }

    // ── fixItemFileNames ────────────────────────────────────────────────

    @Test
    fun fixFileNames_renamesMisnamedFile() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        File(dir, "ugc_111.bin").writeText("data")
        val items = listOf(makeItem(111).copy(fileName = "my_mod.vpk"))

        WorkshopManager.fixItemFileNames(items, workshopContentDir)

        assertFalse(File(dir, "ugc_111.bin").exists())
        assertTrue(File(dir, "my_mod.vpk").exists())
    }

    @Test
    fun fixFileNames_skipsWhenCorrectNameExists() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        File(dir, "my_mod.vpk").writeText("data")
        val items = listOf(makeItem(111).copy(fileName = "my_mod.vpk"))

        WorkshopManager.fixItemFileNames(items, workshopContentDir)

        assertTrue(File(dir, "my_mod.vpk").exists())
    }

    @Test
    fun fixFileNames_skipsEmptyFileName() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        File(dir, "ugc_111.bin").writeText("data")
        val items = listOf(makeItem(111).copy(fileName = ""))

        WorkshopManager.fixItemFileNames(items, workshopContentDir)

        // File should remain untouched
        assertTrue(File(dir, "ugc_111.bin").exists())
    }

    @Test
    fun fixFileNames_skipsWhenMultipleContentFiles() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        File(dir, "file_a.bin").writeText("data")
        File(dir, "file_b.bin").writeText("data")
        val items = listOf(makeItem(111).copy(fileName = "my_mod.vpk"))

        WorkshopManager.fixItemFileNames(items, workshopContentDir)

        // Neither file should be renamed because there are multiple content files
        assertTrue(File(dir, "file_a.bin").exists())
        assertTrue(File(dir, "file_b.bin").exists())
        assertFalse(File(dir, "my_mod.vpk").exists())
    }

    @Test
    fun fixFileNames_ignoresDotfiles() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        File(dir, ".workshop_complete").writeText("1000")
        File(dir, "ugc_111.bin").writeText("data")
        val items = listOf(makeItem(111).copy(fileName = "my_mod.vpk"))

        WorkshopManager.fixItemFileNames(items, workshopContentDir)

        // .workshop_complete should not count as a content file
        assertTrue(File(dir, "my_mod.vpk").exists())
        assertTrue(File(dir, ".workshop_complete").exists())
    }

    @Test
    fun fixFileNames_ckmSkipsExtractedProducts() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        // After CKM extraction, an .esp file remains — don't rename it back to .ckm
        File(dir, "dragonborn.esp").writeText("TES4 data")
        val items = listOf(makeItem(111).copy(fileName = "dragonborn.ckm"))

        WorkshopManager.fixItemFileNames(items, workshopContentDir)

        // Should NOT rename .esp back to .ckm
        assertTrue(File(dir, "dragonborn.esp").exists())
        assertFalse(File(dir, "dragonborn.ckm").exists())
    }

    @Test
    fun fixFileNames_stripsPathFromFileName() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        File(dir, "ugc_111.bin").writeText("data")
        // Steam sometimes includes a path prefix in fileName
        val items = listOf(makeItem(111).copy(fileName = "mods/my_mod.vpk"))

        WorkshopManager.fixItemFileNames(items, workshopContentDir)

        assertTrue(File(dir, "my_mod.vpk").exists())
    }

    @Test
    fun fixFileExtensions_preservesKnownZipContainerPayloadExtensions() {
        val dir = File(workshopContentDir, "111").apply { mkdirs() }
        val jarFile = File(dir, "mod.jar")
        val groFile = File(dir, "mod.gro")
        writeZipPayload(jarFile)
        writeZipPayload(groFile)

        WorkshopManager.fixFileExtensions(workshopContentDir)

        assertTrue(jarFile.exists())
        assertTrue(groFile.exists())
        assertFalse(File(dir, "mod.jar.zip").exists())
        assertFalse(File(dir, "mod.gro.zip").exists())
    }

    @Test
    fun runPostProcessing_restoresZipPayloadNamesBeforeExtraction() = runBlocking {
        useSteamWorkshopContentDir(646570)
        val slayDir = File(workshopContentDir, "111").apply { mkdirs() }
        writeZipPayload(File(slayDir, "mod.jar.zip"))

        WorkshopManager.runPostProcessing(
            downloadedItems = null,
            allItems = emptyList(),
            workshopContentDir = workshopContentDir,
        )

        assertTrue(File(slayDir, "mod.jar").exists())
        assertFalse(File(slayDir, "mod.jar.zip").exists())
        assertFalse(File(slayDir, "inside.txt").exists())
        assertFalse(File(slayDir, ".zip_extracted").exists())

        useSteamWorkshopContentDir(564310)
        val seriousSamDir = File(workshopContentDir, "222").apply { mkdirs() }
        writeZipPayload(File(seriousSamDir, "mod.gro.zip"))

        WorkshopManager.runPostProcessing(
            downloadedItems = null,
            allItems = emptyList(),
            workshopContentDir = workshopContentDir,
        )

        assertTrue(File(seriousSamDir, "mod.gro").exists())
        assertFalse(File(seriousSamDir, "mod.gro.zip").exists())
        assertFalse(File(seriousSamDir, "inside.txt").exists())
        assertFalse(File(seriousSamDir, ".zip_extracted").exists())
    }

    @Test
    fun extractZipMods_skipsZipExtractionForZipPayloadGames() {
        listOf(646570, 564310, 1794680).forEachIndexed { index, appId ->
            useSteamWorkshopContentDir(appId)
            val itemDir = File(workshopContentDir, (300 + index).toString()).apply { mkdirs() }
            val zipFile = File(itemDir, "payload.zip")
            writeZipPayload(zipFile)

            WorkshopManager.extractZipMods(workshopContentDir)

            assertTrue(zipFile.exists())
            assertFalse(File(itemDir, "inside.txt").exists())
            assertFalse(File(itemDir, ".zip_extracted").exists())
        }
    }

    private fun markZipExtracted(itemId: Long) {
        File(WorkshopManager.itemStateDir(File(workshopContentDir, itemId.toString())), "zip_extracted")
            .apply { parentFile?.mkdirs() }
            .createNewFile()
    }

    @Test
    fun sync_vampireSurvivorsItemExtractedByOlderBuild_needsSync() {
        useSteamWorkshopContentDir(1794680)
        markComplete(111)
        addContent(111, "MinaTheHollower/character.json")
        markZipExtracted(111)

        val items = listOf(makeItem(111, appId = 1794680))

        assertEquals(items, WorkshopManager.getItemsNeedingSync(items, workshopContentDir))
        assertTrue(File(workshopContentDir, "111/MinaTheHollower/character.json").exists())
    }

    @Test
    fun sync_vampireSurvivorsItemWithZip_isUpToDate() {
        useSteamWorkshopContentDir(1794680)
        markComplete(111)
        writeZipPayload(File(workshopContentDir, "111/MinaTheHollower.zip"))

        val items = listOf(makeItem(111, appId = 1794680))

        assertTrue(WorkshopManager.getItemsNeedingSync(items, workshopContentDir).isEmpty())
    }

    @Test
    fun sync_vampireSurvivorsZipNextToExtractedFiles_needsSync() {
        useSteamWorkshopContentDir(1794680)
        markComplete(111)
        addContent(111, "character.json")
        writeZipPayload(File(workshopContentDir, "111/JillStingray.zip"))
        markZipExtracted(111)

        val items = listOf(makeItem(111, appId = 1794680))

        assertEquals(items, WorkshopManager.getItemsNeedingSync(items, workshopContentDir))
    }

    @Test
    fun sync_vampireSurvivorsZipOnlyWithOldMarker_isUpToDate() {
        useSteamWorkshopContentDir(1794680)
        markComplete(111)
        writeZipPayload(File(workshopContentDir, "111/MinaTheHollower.zip"))
        markZipExtracted(111)

        val items = listOf(makeItem(111, appId = 1794680))

        assertTrue(WorkshopManager.getItemsNeedingSync(items, workshopContentDir).isEmpty())
    }

    @Test
    fun clearItemBeforeDownload_removesVampireSurvivorsFilesAndState() {
        useSteamWorkshopContentDir(1794680)
        markComplete(111)
        addContent(111, "MinaTheHollower/character.json")
        markZipExtracted(111)
        markComplete(222)
        writeZipPayload(File(workshopContentDir, "222/OldName.zip"))

        WorkshopManager.clearItemBeforeDownload(makeItem(111, appId = 1794680), workshopContentDir)
        WorkshopManager.clearItemBeforeDownload(makeItem(222, appId = 1794680), workshopContentDir)

        listOf("111", "222").forEach { id ->
            val itemDir = File(workshopContentDir, id)
            assertFalse(itemDir.exists())
            assertFalse(WorkshopManager.itemStateDir(itemDir).exists())
        }
    }

    @Test
    fun clearItemBeforeDownload_leavesOtherGamesAlone() {
        markComplete(111)
        addContent(111, "mod/data.bin")
        markZipExtracted(111)

        WorkshopManager.clearItemBeforeDownload(makeItem(111), workshopContentDir)

        assertTrue(File(workshopContentDir, "111/mod/data.bin").exists())
        assertTrue(markerFile(111).exists())
    }
}
