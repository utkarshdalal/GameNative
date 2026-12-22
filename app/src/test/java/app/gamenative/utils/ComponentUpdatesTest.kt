package app.gamenative.utils

import app.gamenative.utils.ComponentUpdates.Component
import app.gamenative.utils.ComponentUpdates.ContainerState
import app.gamenative.utils.ComponentUpdates.PendingUpdate
import com.winlator.container.Container
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ComponentUpdatesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val body = """
        {"schema":1,"proton":{"arm64ec":"proton-11.0-3-arm64ec-9","x86_64":"proton-11.0-3-x86_64-4"},
         "fexcore":"2611-gn-14","box64":"0.4.4-1","turnip":null,"dxvk":null,"vkd3d":null,"future":{"a":1}}
    """.trimIndent()
    private val latest = ComponentUpdates.parse(body)!!

    @Before
    fun setUp() {
        ComponentUpdates.lastAttemptAt = 0L
    }

    private fun state(
        wine: String,
        variant: String = Container.BIONIC,
        realSteam: Boolean = false,
        fex: String = "2610-gn-5",
        box64: String = "0.4.2",
    ) = ContainerState(variant, wine, realSteam, fex, box64)

    private var nextId = 0

    private fun container(wine: String, fex: String = "2610-gn-5", box64: String = "0.4.2") =
        Container("STEAM_${++nextId}").apply {
            rootDir = tmp.newFolder()
            containerVariant = Container.BIONIC
            wineVersion = wine
            setFEXCoreVersion(fex)
            box64Version = box64
        }

    @Test
    fun parsesFullAnswerAndIgnoresUnknownKeys() {
        assertEquals("proton-11.0-3-arm64ec-9", latest.proton?.arm64ec)
        assertEquals("proton-11.0-3-x86_64-4", latest.proton?.x86)
        assertEquals("2611-gn-14", latest.fexcore)
        assertEquals("0.4.4-1", latest.box64)
        assertNull(latest.turnip)
    }

    @Test
    fun nullProtonMeansNoProtonUpdate() {
        val off = ComponentUpdates.parse("""{"schema":1,"proton":null,"fexcore":null,"box64":null}""")!!
        assertNull(off.proton)
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-2-arm64ec-1"), off))
        assertNull(ComponentUpdates.fexTarget(state("proton-11.0-2-arm64ec-1"), off))
        val oneSide = ComponentUpdates.parse("""{"schema":1,"proton":{"x86_64":"proton-11.0-3-x86_64-4"}}""")!!
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-2-arm64ec-1"), oneSide))
    }

    @Test
    fun malformedOrErrorBodiesDoNotParse() {
        assertNull(ComponentUpdates.parse(""))
        assertNull(ComponentUpdates.parse("not json"))
        assertNull(ComponentUpdates.parse("""{"error":"rate limited"}"""))
    }

    @Test
    fun protonMovesToTheNewerBuildAcrossLinesButNeverBack() {
        assertEquals("proton-11.0-3-arm64ec-9", ComponentUpdates.protonTarget(state("proton-11.0-3-arm64ec-2"), latest))
        assertEquals("proton-11.0-3-x86_64-4", ComponentUpdates.protonTarget(state("proton-11.0-3-x86_64-1"), latest))
        assertEquals("proton-11.0-3-arm64ec-9", ComponentUpdates.protonTarget(state("proton-10.0-arm64ec-2"), latest))
        assertEquals("proton-11.0-3-arm64ec-9", ComponentUpdates.protonTarget(state("proton-11.0-1-arm64ec-1"), latest))
        assertEquals("proton-11.0-3-x86_64-4", ComponentUpdates.protonTarget(state("proton-11.0-2-x86_64-13"), latest))
        assertEquals("proton-11.0-3-x86_64-4", ComponentUpdates.protonTarget(state("proton-10.0-4-x86_64-1"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-3-arm64ec-9"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-3-arm64ec-12"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-12.0-1-arm64ec-1"), latest))
    }

    @Test
    fun arm64ecContainerNeverGetsTheX86Build() {
        val swapped = latest.copy(proton = LatestProton(arm64ec = "proton-11.0-3-x86_64-4", x86 = "proton-11.0-3-arm64ec-9"))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-2-arm64ec-1"), swapped))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-2-x86_64-1"), swapped))
    }

    @Test
    fun otherWineAndOddIdsAreLeftAlone() {
        assertNull(ComponentUpdates.protonTarget(state("wine-9.2-x86_64"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-3-arm64ec-test"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-2-arm64ec-1", variant = Container.GLIBC), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-2-arm64ec-1"), latest.copy(proton = LatestProton(arm64ec = "nightly"))))
    }

    @Test
    fun protonLeftAloneWhenLaunchWouldNotRepatch() {
        val booted = container("proton-11.0-3-arm64ec-2").apply { putExtra("appVersion", "31") }
        assertTrue(ComponentUpdates.byRules(booted, latest).none { it.component == Component.PROTON })
        booted.putExtra("appliedWineVersion", "proton-11.0-3-arm64ec-2")
        booted.putExtra("appliedContainerVariant", Container.BIONIC)
        assertEquals("proton-11.0-3-arm64ec-9", ComponentUpdates.byRules(booted, latest).first().to)
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-3-arm64ec-2").copy(protonSwitchSafe = false), latest))
    }

    @Test
    fun realSteamX86ContainerIsNotUpdated() {
        val s = state("proton-11.0-2-x86_64-1", realSteam = true, box64 = "0.3.7")
        assertNull(ComponentUpdates.protonTarget(s, latest))
        assertNull(ComponentUpdates.box64Target(s, latest))
        assertEquals("proton-11.0-3-arm64ec-9", ComponentUpdates.protonTarget(state("proton-11.0-3-arm64ec-1", realSteam = true), latest))
    }

    @Test
    fun fexOnlyOnArm64ecAndOnlyGnBuilds() {
        assertEquals("2611-gn-14", ComponentUpdates.fexTarget(state("proton-11.0-3-arm64ec-2", fex = "2611-gn-13"), latest))
        assertEquals("2611-gn-14", ComponentUpdates.fexTarget(state("proton-11.0-3-ARM64EC-2", fex = "2610-gn-20"), latest))
        assertNull(ComponentUpdates.fexTarget(state("proton-11.0-3-x86_64-2", fex = "2610-gn-5"), latest))
        assertNull(ComponentUpdates.fexTarget(state("proton-11.0-3-arm64ec-2", fex = "2507"), latest))
        assertNull(ComponentUpdates.fexTarget(state("proton-11.0-3-arm64ec-2", fex = "2611-gn-9917"), latest))
        assertNull(ComponentUpdates.fexTarget(state("proton-11.0-3-arm64ec-2", fex = "2612-gn-1"), latest))
        assertNull(ComponentUpdates.fexTarget(state("proton-11.0-3-arm64ec-2", fex = "2610-gn-5"), latest.copy(fexcore = "2611")))
    }

    @Test
    fun box64OnlyOnX86ProtonAndOnlyForward() {
        assertEquals("0.4.4-1", ComponentUpdates.box64Target(state("proton-11.0-2-x86_64-1", box64 = "0.4.2"), latest))
        assertEquals("0.4.4-1", ComponentUpdates.box64Target(state("proton-11.0-2-x86_64-1", box64 = "0.4.4"), latest))
        assertNull(ComponentUpdates.box64Target(state("proton-11.0-2-arm64ec-1", box64 = "0.4.2"), latest))
        assertNull(ComponentUpdates.box64Target(state("proton-11.0-2-x86_64-1", box64 = "0.4.4-1"), latest))
        assertNull(ComponentUpdates.box64Target(state("proton-11.0-2-x86_64-1", box64 = "0.5.0"), latest))
        assertNull(ComponentUpdates.box64Target(state("proton-11.0-2-x86_64-1", box64 = "0.3.7 (Default)"), latest))
    }

    @Test
    fun cacheIsUsedForADayAndKeptOnFailure() = runBlocking {
        val day = 24 * 60 * 60 * 1000L
        var fetches = 0
        var stored: String? = null
        suspend fun load(cached: String, at: Long, now: Long, answer: String?) = ComponentUpdates.loadLatest(
            cachedJson = cached, fetchedAt = at, now = now, online = true,
            fetch = { fetches++; answer }, store = { b, _ -> stored = b },
        )

        assertEquals(latest, load(body, 1_000L, 1_000L + day - 1, "{}"))
        assertEquals(0, fetches)

        assertEquals(latest, load(body, 1_000L, 1_000L + day, """{"error":"rate limited"}"""))
        assertEquals(1, fetches)
        assertNull(stored)

        ComponentUpdates.lastAttemptAt = 0L
        val newer = body.replace("2611-gn-14", "2611-gn-15")
        assertEquals("2611-gn-15", load(body, 1_000L, 1_000L + day, newer)?.fexcore)
        assertEquals(newer, stored)

        val offline = ComponentUpdates.loadLatest(body, 0L, 10 * day, online = false, fetch = { fetches++; newer }, store = { _, _ -> })
        assertEquals(latest, offline)
        assertEquals(2, fetches)
    }

    @Test
    fun failedFetchIsNotRetriedOnEveryCall() = runBlocking {
        var fetches = 0
        repeat(3) { ComponentUpdates.loadLatest("", 0L, 5_000L + it, online = true, fetch = { fetches++; null }, store = { _, _ -> }) }
        assertEquals(1, fetches)
    }

    @Test
    fun updateWritesTargetsAndMarksThem() {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        val other = container("proton-11.0-3-arm64ec-3", fex = "2611-gn-10")
        val pending = ComponentUpdates.byRules(c, latest)
        assertEquals(
            listOf(
                PendingUpdate(Component.PROTON, "proton-11.0-3-arm64ec-2", "proton-11.0-3-arm64ec-9"),
                PendingUpdate(Component.FEXCORE, "2611-gn-13", "2611-gn-14"),
            ),
            pending,
        )
        assertTrue(ComponentUpdates.appliedOn(c).isEmpty())

        assertEquals(pending, ComponentUpdates.write(c, pending, running = false))
        assertEquals("proton-11.0-3-arm64ec-9", c.wineVersion)
        assertEquals("2611-gn-14", c.getFEXCoreVersion())
        assertEquals(listOf(Component.PROTON, Component.FEXCORE), ComponentUpdates.appliedOn(c))
        assertTrue(ComponentUpdates.byRules(c, latest).isEmpty())

        assertEquals("proton-11.0-3-arm64ec-3", other.wineVersion)
        assertTrue(ComponentUpdates.appliedOn(other).isEmpty())

        c.wineVersion = "proton-11.0-3-arm64ec-7"
        assertEquals(listOf(Component.FEXCORE), ComponentUpdates.appliedOn(c))
    }

    @Test
    fun runningContainerIsNotChanged() {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        assertTrue(ComponentUpdates.write(c, ComponentUpdates.byRules(c, latest), running = true).isEmpty())
        assertEquals("proton-11.0-3-arm64ec-2", c.wineVersion)
        assertEquals("2611-gn-13", c.getFEXCoreVersion())
        assertTrue(ComponentUpdates.appliedOn(c).isEmpty())
    }

    @Test
    fun onlyBuildsLaunchCanFetchAreOffered() {
        val updates = listOf(
            PendingUpdate(Component.PROTON, "proton-11.0-3-arm64ec-2", "proton-11.0-3-arm64ec-9"),
            PendingUpdate(Component.FEXCORE, "2611-gn-13", "2611-gn-14"),
        )
        val none = ComponentUpdates.reachable(updates, { emptyList() }) { _, _ -> false }
        assertTrue(none.isEmpty())

        val installed = ComponentUpdates.reachable(updates, { if (it == Component.FEXCORE) listOf("2611-gn-14") else emptyList() }) { _, _ -> false }
        assertEquals(listOf(Component.FEXCORE), installed.map { it.component })

        val listed = ComponentUpdates.reachable(updates, { emptyList() }) { c, _ -> c == Component.PROTON }
        assertEquals(listOf(Component.PROTON), listed.map { it.component })
    }

    private val bothPending = listOf(
        PendingUpdate(Component.PROTON, "proton-11.0-3-arm64ec-2", "proton-11.0-3-arm64ec-9"),
        PendingUpdate(Component.FEXCORE, "2611-gn-13", "2611-gn-14"),
    )

    @Test
    fun pressWritesOnlyAfterTheInstallSucceeds() = runBlocking {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        var wineDuringInstall: String? = null
        val written = ComponentUpdates.installThenWrite(c, bothPending, running = { false }, present = { true }) {
            wineDuringInstall = c.wineVersion
            true
        }
        assertEquals("proton-11.0-3-arm64ec-2", wineDuringInstall)
        assertEquals(bothPending, written)
        assertEquals("proton-11.0-3-arm64ec-9", c.wineVersion)
        assertEquals("2611-gn-14", c.getFEXCoreVersion())
    }

    @Test
    fun failedInstallWritesNothing() = runBlocking {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        assertTrue(ComponentUpdates.installThenWrite(c, bothPending, running = { false }, present = { true }) { false }.isEmpty())
        assertEquals("proton-11.0-3-arm64ec-2", c.wineVersion)
        assertEquals("2611-gn-13", c.getFEXCoreVersion())
        assertTrue(ComponentUpdates.appliedOn(c).isEmpty())
    }

    @Test
    fun gameStartedDuringTheInstallBlocksTheWrite() = runBlocking {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        var running = false
        var installs = 0
        assertTrue(ComponentUpdates.installThenWrite(c, bothPending, running = { running }, present = { true }) { installs++; running = true; true }.isEmpty())
        assertEquals("proton-11.0-3-arm64ec-2", c.wineVersion)
        assertTrue(ComponentUpdates.installThenWrite(c, bothPending, running = { true }, present = { true }) { installs++; true }.isEmpty())
        assertEquals(1, installs)
    }

    @Test
    fun secondPressWhileInstallingDoesNothing() = runBlocking {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        var installs = 0
        var inner: List<PendingUpdate>? = null
        val outer = ComponentUpdates.installThenWrite(c, bothPending, running = { false }, present = { true }) {
            installs++
            inner = ComponentUpdates.installThenWrite(c, bothPending, running = { false }, present = { true }) { installs++; true }
            true
        }
        assertEquals(1, installs)
        assertTrue(inner!!.isEmpty())
        assertEquals(bothPending, outer)
        val again = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        assertEquals(bothPending, ComponentUpdates.installThenWrite(again, bothPending, running = { false }, present = { true }) { true })
    }

    @Test
    fun installConfigNamesExactlyTheTargetBuilds() {
        val arm = ComponentUpdates.installConfig(state("proton-11.0-3-arm64ec-2", fex = "2611-gn-13"), "FEXCore", bothPending)
        assertEquals(
            mapOf(
                "containerVariant" to Container.BIONIC,
                "wineVersion" to "proton-11.0-3-arm64ec-9",
                "emulator" to "FEXCore",
                "fexcoreVersion" to "2611-gn-14",
            ),
            arm.mapValues { it.value.toString().trim('"') },
        )
        val x86 = ComponentUpdates.installConfig(
            state("proton-10.0-4-x86_64-1"),
            "",
            listOf(PendingUpdate(Component.BOX64, "0.4.2", "0.4.4-1")),
        )
        assertEquals("proton-10.0-4-x86_64-1", x86["wineVersion"].toString().trim('"'))
        assertEquals("0.4.4-1", x86["box64Version"].toString().trim('"'))
        assertNull(x86["fexcoreVersion"])
    }

    @Test
    fun noOfferWhileOffline() {
        assertTrue(ComponentUpdates.shown(online = false, bothPending).isEmpty())
        assertEquals(bothPending, ComponentUpdates.shown(online = true, bothPending))
    }

    @Test
    fun buildMissingAfterTheInstallWritesNothing() = runBlocking {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        assertTrue(ComponentUpdates.installThenWrite(c, bothPending, running = { false }, present = { false }) { true }.isEmpty())
        assertEquals("proton-11.0-3-arm64ec-2", c.wineVersion)
        val onlyFex = { comp: Component -> if (comp == Component.FEXCORE) listOf("2611-gn-14") else emptyList() }
        assertTrue(!ComponentUpdates.onDevice(bothPending, onlyFex))
        assertTrue(ComponentUpdates.onDevice(bothPending.drop(1), onlyFex))
    }
}
