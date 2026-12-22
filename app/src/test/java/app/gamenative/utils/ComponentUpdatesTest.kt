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
    fun protonMovesOnlyWithinItsLineAndOnlyForward() {
        assertEquals("proton-11.0-3-arm64ec-9", ComponentUpdates.protonTarget(state("proton-11.0-3-arm64ec-2"), latest))
        assertEquals("proton-11.0-3-x86_64-4", ComponentUpdates.protonTarget(state("proton-11.0-3-x86_64-1"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-10.0-arm64ec-2"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-1-arm64ec-1"), latest))
        assertNull(ComponentUpdates.protonTarget(state("proton-11.0-2-x86_64-13"), latest))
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
        assertTrue(ComponentUpdates.pendingFor(booted, latest).none { it.component == Component.PROTON })
        booted.putExtra("appliedWineVersion", "proton-11.0-3-arm64ec-2")
        booted.putExtra("appliedContainerVariant", Container.BIONIC)
        assertEquals("proton-11.0-3-arm64ec-9", ComponentUpdates.pendingFor(booted, latest).first().to)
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

    private fun applyPlan(
        vararg containers: Container,
        to: LatestComponents = latest,
        unavailable: Set<Pair<Component, String>> = emptySet(),
        running: (Container) -> Boolean = { false },
    ): ComponentUpdates.ApplyResult {
        var asked: List<Pair<Component, String>> = emptyList()
        val result = runBlocking {
            ComponentUpdates.applyPlan(containers.toList(), to, running) { needed ->
                asked = needed
                needed.filter { it in unavailable }.map { (c, v) -> ComponentUpdates.SkippedBuild(c, v, ComponentUpdates.SkipReason.INSTALL_FAILED) }
            }
        }
        lastAsked = asked
        return result
    }

    private var lastAsked: List<Pair<Component, String>> = emptyList()

    @Test
    fun applyAndRevertRoundTrip() {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        val pending = ComponentUpdates.pendingFor(c, latest)
        assertEquals(
            listOf(
                PendingUpdate(Component.PROTON, "proton-11.0-3-arm64ec-2", "proton-11.0-3-arm64ec-9"),
                PendingUpdate(Component.FEXCORE, "2611-gn-13", "2611-gn-14"),
            ),
            pending,
        )

        assertTrue(!ComponentUpdates.canRevert(c))
        val result = applyPlan(c)
        assertEquals(1, result.updated.size)
        assertTrue(ComponentUpdates.canRevert(c))
        assertEquals("proton-11.0-3-arm64ec-9", c.wineVersion)
        assertEquals("2611-gn-14", c.getFEXCoreVersion())
        assertEquals(listOf(Component.PROTON, Component.FEXCORE), ComponentUpdates.appliedOn(c))
        assertTrue(ComponentUpdates.pendingFor(c, latest).isEmpty())

        assertEquals(listOf(Component.PROTON, Component.FEXCORE), ComponentUpdates.revert(c))
        assertEquals("proton-11.0-3-arm64ec-2", c.wineVersion)
        assertEquals("2611-gn-13", c.getFEXCoreVersion())
        assertTrue(ComponentUpdates.appliedOn(c).isEmpty())
        assertTrue(!ComponentUpdates.canRevert(c))
        assertTrue(ComponentUpdates.revert(c).isEmpty())
    }

    @Test
    fun secondUpdateStillRevertsToTheOriginal() {
        val c = container("proton-11.0-3-arm64ec-2")
        val first = latest.copy(proton = LatestProton(arm64ec = "proton-11.0-3-arm64ec-8"), fexcore = null)
        applyPlan(c, to = first)
        applyPlan(c, to = latest.copy(fexcore = null))
        assertEquals("proton-11.0-3-arm64ec-9", c.wineVersion)
        ComponentUpdates.revert(c)
        assertEquals("proton-11.0-3-arm64ec-2", c.wineVersion)
    }

    @Test
    fun handChangedValueIsNotReverted() {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        applyPlan(c)
        c.wineVersion = "proton-11.0-3-arm64ec-7"
        c.setFEXCoreVersion("2611-gn-13")
        assertTrue(!ComponentUpdates.canRevert(c))
        c.setFEXCoreVersion("2611-gn-14")
        assertTrue(ComponentUpdates.canRevert(c))

        assertEquals(listOf(Component.FEXCORE), ComponentUpdates.revert(c))
        assertEquals("proton-11.0-3-arm64ec-7", c.wineVersion)
        assertEquals("2611-gn-13", c.getFEXCoreVersion())
        assertTrue(ComponentUpdates.revert(c).isEmpty())
    }

    @Test
    fun unavailableBuildsAndRunningContainersAreSkipped() {
        val a = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        val b = container("proton-11.0-3-x86_64-1", box64 = "0.4.2")
        val result = applyPlan(a, b, unavailable = setOf(Component.PROTON to "proton-11.0-3-arm64ec-9")) { it === b }

        assertEquals("proton-11.0-3-arm64ec-2", a.wineVersion)
        assertEquals("2611-gn-14", a.getFEXCoreVersion())
        assertEquals(listOf(Component.FEXCORE), result.updated.single().updates.map { it.component })
        assertEquals(listOf(Component.PROTON), result.skippedBuilds.map { it.component })
        assertEquals("proton-11.0-3-x86_64-1", b.wineVersion)
        assertEquals("0.4.2", b.box64Version)
        assertEquals(listOf(b.id), result.skippedRunning)
        assertTrue(lastAsked.none { it.second == "proton-11.0-3-x86_64-4" || it.second == "0.4.4-1" })
    }

    @Test
    fun runningContainerAloneIsSkippedAndUnchanged() {
        val c = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        val result = applyPlan(c) { true }
        assertEquals(listOf(c.id), result.skippedRunning)
        assertTrue(result.updated.isEmpty())
        assertTrue(lastAsked.isEmpty())
        assertEquals("proton-11.0-3-arm64ec-2", c.wineVersion)
        assertEquals("2611-gn-13", c.getFEXCoreVersion())
        assertTrue(!ComponentUpdates.canRevert(c))
    }

    @Test
    fun applyingOneContainerLeavesOthersUntouched() {
        val game = container("proton-11.0-3-arm64ec-2", fex = "2611-gn-13")
        val other = container("proton-11.0-3-arm64ec-3", fex = "2611-gn-10")
        val result = applyPlan(game)
        assertEquals(listOf(game.id), result.updated.map { it.containerId })
        assertEquals("proton-11.0-3-arm64ec-9", game.wineVersion)
        assertEquals("proton-11.0-3-arm64ec-3", other.wineVersion)
        assertEquals("2611-gn-10", other.getFEXCoreVersion())
        assertTrue(!ComponentUpdates.canRevert(other))
    }

    @Test
    fun downloadsListOnlyWhatIsNotInstalled() {
        val needed = listOf(Component.PROTON to "proton-11.0-3-arm64ec-9", Component.FEXCORE to "2611-gn-14")
        val installed = mapOf(Component.PROTON to listOf("proton-11.0-3-arm64ec-9"), Component.FEXCORE to listOf("2611-gn-14"))
        val entries = mapOf("proton-11.0-3-arm64ec-9" to "Proton 11.0-3 ARM64ec (9)")

        assertTrue(ComponentUpdates.downloadsNeeded(needed, { installed[it].orEmpty() }) { _, v -> entries[v] }.isEmpty())

        val downloads = ComponentUpdates.downloadsNeeded(needed, { emptyList() }) { _, v -> entries[v] }
        assertEquals(
            listOf(
                ComponentUpdates.Download(Component.PROTON, "proton-11.0-3-arm64ec-9", "Proton 11.0-3 ARM64ec (9)"),
                ComponentUpdates.Download(Component.FEXCORE, "2611-gn-14", null),
            ),
            downloads,
        )
    }
}
