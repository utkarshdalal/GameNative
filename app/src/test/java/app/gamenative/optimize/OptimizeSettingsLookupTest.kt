package app.gamenative.optimize

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How a lever finds its settings file, and where it may create one. */
class OptimizeSettingsLookupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var roots: PathRoots
    private lateinit var prefix: File
    private lateinit var home: File
    private lateinit var install: File
    private lateinit var local: File

    @Before
    fun setUp() {
        prefix = File(tmp.root, "xuser-1/.wine").also { it.mkdirs() }
        home = File(prefix, "drive_c/users/xuser").also { it.mkdirs() }
        install = File(tmp.root, "games/Arena").also { it.mkdirs() }
        local = File(home, "AppData/Local").also { it.mkdirs() }
        roots = PathRoots(install, prefix, home)
    }

    private fun file(path: File, mtime: Long? = null, text: String = "[S]\nk=3\n"): File = path.also {
        it.parentFile?.mkdirs()
        it.writeText(text)
        if (mtime != null) it.setLastModified(mtime)
    }

    private fun resolve(template: String, create: Boolean = false, maxFolders: Int = OptimizePaths.MAX_LISTED_FOLDERS): String? =
        OptimizePaths.resolve(roots, template, create, maxFolders = maxFolders)?.canonicalPath

    private fun lever(path: String, vararg alternatives: String, create: Boolean = false, pickNewest: Boolean = false) = Lever.EngineFile(
        path, "ini", "default", create, listOf(FileOp("set", "S", "k", "1")),
        pathAlternatives = alternatives.toList(), pickNewest = pickNewest,
    )

    @Test
    fun aFileIsCreatedOnlyInAFolderThatExists() {
        val folder = File(home, "Documents/Arena Game/settings")
        val count = OptimizeApplier.OpCount()
        assertNull(OptimizeApplier.applyFile(0, lever("{documentsPath}/Arena Game/settings/profile.cfg", create = true), roots, tmp.newFolder(), false, count))
        assertEquals(1, count.missing)
        assertFalse(count.files.getJSONObject(0).getBoolean("found"))
        assertFalse(File(home, "Documents/Arena Game").exists())

        folder.mkdirs()
        val record = OptimizeApplier.applyFile(
            0, lever("{documentsPath}/Arena Game/settings/profile.cfg", create = true), roots, tmp.newFolder(), false, OptimizeApplier.OpCount(),
        )!!
        val created = File(folder, "profile.cfg")
        assertEquals(created.absolutePath, record.getString("path"))
        assertTrue(created.isFile)
        OptimizeReverter.revertFile(record)
        assertFalse(created.exists())
    }

    @Test
    fun theFirstCandidateWhoseFolderExistsGetsTheNewFile() {
        File(home, "Saved Games/Arena").mkdirs()
        val target = OptimizeApplier.leverFile(
            roots,
            lever("{documentsPath}/Arena/a.ini", "{userProfilePath}/Saved Games/Arena/a.ini", create = true),
        )
        assertEquals(File(home, "Saved Games/Arena/a.ini").canonicalPath, target?.canonicalPath)
        assertFalse(File(home, "Documents/Arena").exists())
    }

    @Test
    fun anExistingFileStillWinsOverAnEarlierFolderToCreateIn() {
        File(home, "Documents/Arena").mkdirs()
        val existing = file(File(home, "Saved Games/Arena/a.ini"))
        val target = OptimizeApplier.leverFile(
            roots,
            lever("{documentsPath}/Arena/a.ini", "{userProfilePath}/Saved Games/Arena/a.ini", create = true),
        )
        assertEquals(existing.canonicalPath, target?.canonicalPath)
    }

    @Test
    fun aNamedFolderAtAnyDepthThenTheNewestFileBelowIt() {
        val current = file(File(local, "Studio/Store/1234/Arena/Saved/Config/Windows/GameUserSettings.ini"), 2_000_000L)
        file(File(local, "Studio/Archive/Arena/Saved/Config/Windows/GameUserSettings.ini"), 1_000_000L)
        file(File(local, "Studio/Store/Other/Saved/Config/Windows/GameUserSettings.ini"), 9_000_000L)
        assertEquals(current.canonicalPath, resolve("{localAppDataPath}/Studio/**/arena/**/GameUserSettings.ini"))
        assertNull(resolve("{localAppDataPath}/Studio/**/Missing/**/GameUserSettings.ini"))
    }

    @Test
    fun aFileNamePatternMatchesTheNewestFileOfThatShape() {
        val older = file(File(local, "Forge/Config/Windows/WindowsVideoOptions.ini"), 1_000_000L)
        assertEquals(older.canonicalPath, resolve("{localAppDataPath}/Forge/Config/**/*VideoOptions*.ini"))
        val newer = file(File(local, "Forge/Config/WinGDK/WinGDKVideoOptions.ini"), 2_000_000L)
        file(File(local, "Forge/Config/WinGDK/Engine.ini"), 9_000_000L)
        assertEquals(newer.canonicalPath, resolve("{localAppDataPath}/forge/config/**/*videooptions*.INI"))

        val cfg = file(File(local, "Forge/displayStore.cfg"))
        assertEquals(cfg.canonicalPath, resolve("{localAppDataPath}/Forge/display*.cfg"))
        assertEquals(cfg.canonicalPath, resolve("{localAppDataPath}/Forge/display?????.cfg"))
        assertNull(resolve("{localAppDataPath}/Forge/display?.cfg"))
    }

    @Test
    fun aFolderNamePatternOnlyTakesFoldersOfThatShape() {
        val docs = File(home, "Documents/My Games")
        val wanted = file(File(docs, "ArenaRally3Store/Saved/Config/WinGDK/GameUserSettings.ini"), 1_000_000L)
        file(File(docs, "Unrelated/Saved/Config/Windows/GameUserSettings.ini"), 9_000_000L)
        File(docs, "Unrelated").setLastModified(9_000_000L)
        assertEquals(wanted.canonicalPath, resolve("{documentsPath}/My Games/ArenaRally3*/**/GameUserSettings.ini"))
        assertEquals(wanted.canonicalPath, resolve("{documentsPath}/My Games/arenarally3*/Saved/Config/*/GameUserSettings.ini"))
    }

    @Test
    fun aPathWithAPatternIsNeverCreated() {
        val folder = File(local, "Arena/Config").also { it.mkdirs() }
        assertNull(resolve("{localAppDataPath}/Arena/Config/*.ini", create = true))
        assertNull(resolve("{localAppDataPath}/Aren?/Config/new.ini", create = true))
        val count = OptimizeApplier.OpCount()
        assertNull(OptimizeApplier.applyFile(0, lever("{localAppDataPath}/Arena/Config/*.ini", create = true), roots, tmp.newFolder(), false, count))
        assertNull(OptimizeApplier.applyFile(0, lever("{localAppDataPath}/Ar*/Config/new.ini", create = true), roots, tmp.newFolder(), false, count))
        assertEquals(2, count.missing)
        assertEquals(0, folder.listFiles()!!.size)
        assertFalse(OptimizePaths.creatable(File(folder, "*.ini")))
    }

    @Test
    fun aFileNextToTheFileAnEarlierLeverResolvedTo() {
        val config = File(local, "Arena/Saved/Config")
        file(File(config, "Windows/GameUserSettings.ini"), 5_000_000L)
        val stale = file(File(config, "WindowsNoEditor/Engine.ini"), 9_000_000L)
        val dirs = mutableMapOf<Int, File>()
        val main = lever("{localAppDataPath}/Arena/Saved/Config/**/GameUserSettings.ini")
        OptimizeApplier.applyFile(0, main, roots, tmp.newFolder(), false, OptimizeApplier.OpCount(), dirs)!!
        val engine = lever("{dirOf:0}/Engine.ini", create = true)
        val record = OptimizeApplier.applyFile(1, engine, roots, tmp.newFolder(), false, OptimizeApplier.OpCount(), dirs)!!
        val created = File(config, "Windows/Engine.ini")
        assertEquals(created.canonicalPath, File(record.getString("path")).canonicalPath)
        assertEquals("[S]\nk=3\n", stale.readText())
        OptimizeReverter.revertFile(record)
        assertFalse(created.exists())
    }

    @Test
    fun anExistingFileInALaterAlternativeWinsOverCreatingNextToAnEarlierLever() {
        val config = File(local, "Arena/Saved/Config")
        file(File(config, "Windows/GameUserSettings.ini"))
        val existing = file(File(config, "WindowsNoEditor/Engine.ini"))
        val dirs = mutableMapOf<Int, File>()
        OptimizeApplier.applyFile(0, lever("{localAppDataPath}/Arena/Saved/Config/Windows/GameUserSettings.ini"), roots, tmp.newFolder(), false, OptimizeApplier.OpCount(), dirs)!!
        val engine = lever("{dirOf:0}/Engine.ini", "{localAppDataPath}/Arena/Saved/Config/WindowsNoEditor/Engine.ini", create = true)
        val record = OptimizeApplier.applyFile(1, engine, roots, tmp.newFolder(), false, OptimizeApplier.OpCount(), dirs)!!
        assertEquals(existing.canonicalPath, File(record.getString("path")).canonicalPath)
        assertTrue(existing.readText().contains("k=1"))
        assertFalse(File(config, "Windows/Engine.ini").exists())
    }

    @Test
    fun aFileNextToALeverThatFoundNothingIsMissing() {
        val dirs = mutableMapOf<Int, File>()
        val count = OptimizeApplier.OpCount()
        assertNull(OptimizeApplier.applyFile(0, lever("{localAppDataPath}/Arena/**/GameUserSettings.ini"), roots, tmp.newFolder(), false, count, dirs))
        assertNull(OptimizeApplier.applyFile(1, lever("{dirOf:0}/Engine.ini", create = true), roots, tmp.newFolder(), false, count, dirs))
        assertEquals(2, count.missing)
        assertTrue(dirs.isEmpty())
        assertNull(OptimizePaths.resolve(roots, "{dirOf:x}/Engine.ini"))
        assertNull(OptimizePaths.resolve(roots, "{documentsPath}/{dirOf:0}/Engine.ini", dirs = mapOf(0 to local)))
    }

    @Test
    fun theNewestExistingCandidateOnlyWhenTheLeverAsksForIt() {
        val windows = file(File(local, "Arena/Saved/Config/Windows/GameUserSettings.ini"), 1_000_000L)
        val gdk = file(File(local, "Arena/Saved/Config/WinGDK/GameUserSettings.ini"), 2_000_000L)
        val paths = arrayOf("{localAppDataPath}/Arena/Saved/Config/Windows/GameUserSettings.ini", "{localAppDataPath}/Arena/Saved/Config/WinGDK/GameUserSettings.ini")
        assertEquals(windows.canonicalPath, OptimizeApplier.leverFile(roots, lever(paths[0], paths[1]))?.canonicalPath)
        assertEquals(gdk.canonicalPath, OptimizeApplier.leverFile(roots, lever(paths[0], paths[1], pickNewest = true))?.canonicalPath)

        fun parsed(extra: String) = Lever.parse(
            JSONObject("""{"lever_type":"engine_file","payload":{"path":"{localAppDataPath}/a.ini","format":"ini"$extra,"ops":[{"op":"set","section":"S","key":"k","value":"1"}]}}"""),
        ) as Lever.EngineFile
        assertTrue(parsed(",\"pick\":\"newest\"").pickNewest)
        assertFalse(parsed("").pickNewest)
        assertFalse(parsed(",\"pick\":\"first\"").pickNewest)
    }

    @Test
    fun aFolderNamedByAFile() {
        val profiles = File(local, "Studio/accounts")
        val mira = file(File(profiles, "Mira/options.cfg"), 1_000_000L)
        file(File(profiles, "Theo/options.cfg"), 9_000_000L)
        val template = "{localAppDataPath}/Studio/accounts/{nameFrom:current.txt}/options.cfg"
        assertNull(resolve(template))
        file(File(profiles, "current.txt"), text = "Mira\n")
        assertEquals(mira.canonicalPath, resolve(template))
        file(File(profiles, "current.txt"), text = "\uFEFF Mira \r\nTheo\r\n")
        assertEquals(mira.canonicalPath, resolve(template))
        for (bad in listOf("../Theo", "..", "", "M*a", "a/b", "x".repeat(300))) {
            file(File(profiles, "current.txt"), text = bad)
            assertNull(bad, resolve(template))
        }
        assertNull(resolve("{localAppDataPath}/Studio/accounts/{nameFrom:../current.txt}/options.cfg"))
    }

    @Test
    fun goingUpStaysInsideTheRoots() {
        val roaming = file(File(home, "AppData/Roaming/Arena/a.ini"))
        assertEquals(roaming.canonicalPath, resolve("{localAppDataPath}/../Roaming/Arena/a.ini"))
        file(File(install, "Game/Binaries/Win64/Arena.exe"))
        val ini = file(File(install, "Game/Config/a.ini"))
        assertEquals(ini.canonicalPath, resolve("{exeDir:Arena.exe}/../../Config/a.ini"))
        file(File(tmp.root, "games/Other/a.ini"))
        assertNull(resolve("{gameInstallPath}/../Other/a.ini"))
        assertNull(resolve("{gameInstallPath}/Game/../../Other/a.ini"))
        assertNull(resolve("{documentsPath}/../../../../../etc/passwd"))
        assertNull(resolve("{localAppDataPath}/./Arena/a.ini"))
    }

    @Test
    fun aSearchNeverFollowsALinkOutOfTheRoots() {
        val outside = tmp.newFolder("outside")
        file(File(outside, "Saved/Config/Windows/GameUserSettings.ini"), 9_000_000L)
        File(local, "Arena").mkdirs()
        Files.createSymbolicLink(File(local, "Arena/Linked").toPath(), outside.toPath())
        assertNull(resolve("{localAppDataPath}/Arena/**/GameUserSettings.ini"))
        assertNull(resolve("{localAppDataPath}/Arena/**/Config/*/GameUserSettings.ini"))
        val inside = file(File(local, "Arena/Real/Saved/Config/Windows/GameUserSettings.ini"), 1_000_000L)
        assertEquals(inside.canonicalPath, resolve("{localAppDataPath}/Arena/**/GameUserSettings.ini"))
        assertEquals(inside.canonicalPath, resolve("{localAppDataPath}/Arena/**/Config/*/GameUserSettings.ini"))
        assertEquals(inside.canonicalPath, resolve("{localAppDataPath}/Arena/*/Saved/Config/Windows/GameUserSettings.ini"))
        assertEquals(inside.canonicalPath, resolve("{localAppDataPath}/Arena/*e*/Saved/Config/Windows/GameUserSettings.ini"))
    }

    @Test
    fun aNameFileLinkedFromOutsideTheRootsIsRefused() {
        val accounts = File(local, "Studio/accounts")
        file(File(accounts, "Mira/options.cfg"))
        val pointer = file(File(tmp.newFolder("elsewhere"), "current.txt"), text = "Mira\n")
        Files.createSymbolicLink(File(accounts, "current.txt").toPath(), pointer.toPath())
        assertNull(resolve("{localAppDataPath}/Studio/accounts/{nameFrom:current.txt}/options.cfg"))
    }

    @Test
    fun theFolderLimitCountsEveryListingOnce() {
        repeat(40) { File(install, "wide/d$it/inner").mkdirs() }
        val (none, listedCapped) = OptimizePaths.resolveCounted(roots, "{gameInstallPath}/WIDE/**/X/*.cfg", maxFolders = 10)
        assertNull(none)
        assertTrue(listedCapped <= 10)
        val cfg = file(File(install, "wide/d3/inner/x/a.cfg"))
        val (hit, listed) = OptimizePaths.resolveCounted(roots, "{gameInstallPath}/WIDE/**/X/*.cfg")
        assertEquals(cfg.canonicalPath, hit?.canonicalPath)
        // install, wide, the 40 folders, their inner folders and x, each listed once
        assertTrue("$listed", listed in 80..90)
    }

    @Test
    fun aSearchStopsAfterItsFolderLimit() {
        val shallow = file(File(install, "a/hit/config.cfg"), 1_000_000L)
        val deep = file(File(install, "a/b/c/d/hit/config.cfg"), 2_000_000L)
        assertEquals(deep.canonicalPath, resolve("{gameInstallPath}/**/hit/*.cfg"))
        assertNull(resolve("{gameInstallPath}/**/hit/*.cfg", maxFolders = 3))
        assertNull(resolve("{gameInstallPath}/**/hit/**/config.cfg", maxFolders = 3))
        assertEquals(shallow.canonicalPath, resolve("{gameInstallPath}/a/hit/conf*.cfg", maxFolders = 1))
        // The forms served before the limit search as they did.
        assertEquals(deep.canonicalPath, resolve("{gameInstallPath}/**/config.cfg", maxFolders = 1))
    }

    @Test
    fun pathFormsServedTodayResolveAsBefore() {
        val plain = file(File(home, "Documents/The Arena/user.settings"))
        assertEquals(plain.canonicalPath, resolve("{documentsPath}/the arena/USER.settings"))
        assertEquals(File(home, "AppData/Roaming/Arena/new.ini").canonicalPath, resolve("{roamingAppDataPath}/Arena/new.ini"))

        val star = file(File(local, "Arena/Saved/Config/WindowsNoEditor/GameUserSettings.ini"))
        File(local, "Temp/junk").mkdirs()
        File(local, "Temp").setLastModified(9_000_000L)
        File(local, "Arena").setLastModified(1_000_000L)
        star.parentFile!!.setLastModified(1_000_000L)
        assertEquals(star.canonicalPath, resolve("{localAppDataPath}/*/Saved/Config/*/GameUserSettings.ini"))
        File(local, "Arena/Saved/Config/Windows").mkdirs()
        File(local, "Arena/Saved/Config/Windows").setLastModified(9_000_000L)
        assertEquals(
            File(local, "Arena/Saved/Config/Windows/Engine.ini").canonicalPath,
            resolve("{localAppDataPath}/Arena/Saved/Config/*/Engine.ini", create = true),
        )

        val a = file(File(install, "x/y/config.cfg"), 1_000_000L)
        val b = file(File(install, "z/config.cfg"), 3_000_000L)
        assertEquals(b.canonicalPath, resolve("{gameInstallPath}/**/config.cfg"))
        a.setLastModified(5_000_000L)
        assertEquals(a.canonicalPath, resolve("{gameInstallPath}/**/config.cfg"))

        file(File(install, "bin/x64/arena.exe"))
        val exe = file(File(install, "bin/x64/dx12.ini"))
        assertEquals(exe.canonicalPath, resolve("{exeDir:arena.exe}/dx12.ini"))

        val alt = file(File(home, "Documents/My Games/Arena/Saved/Config/WindowsNoEditor/Scalability.ini"))
        val target = OptimizeApplier.leverFile(
            roots,
            lever("{localAppDataPath}/*/Saved/Config/*/Scalability.ini", "{documentsPath}/My Games/*/Saved/Config/*/Scalability.ini"),
        )
        assertEquals(alt.canonicalPath, target?.canonicalPath)

        assertNull(resolve("{runtimeDir}/a.ini"))
        assertNull(resolve("{documentsPath}/{runtimeDir}/a.ini"))
        assertNull(resolve("relative/a.ini"))
        assertNull(resolve("{gameInstallPath}/**"))
    }
}
