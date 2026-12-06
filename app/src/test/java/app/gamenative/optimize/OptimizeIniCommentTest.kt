package app.gamenative.optimize

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Inline `;` comments in ini values, on lines trimmed from shipped game files. */
class OptimizeIniCommentTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // Assetto Corsa cfg/video.ini
    private val video = "[POST_PROCESS]\r\nENABLED=1; on (1) or off (0)\r\nFXAA=1 ; on (1) or off (0)\r\nDOF=3 ; range {0,5} 0 is off\r\n" +
        "\r\n[CAMERA]\r\nMODE=DEFAULT\t\t; DEFAULT | TRIPLE \r\n\r\n[EFFECTS]\r\nMOTION_BLUR=0\r\nFXAA=0\t\t\t\t; doesn't work with OCULUS\r\n" +
        "[VIDEO]\r\nWORLD_DETAIL=5\t\t; 0 to 5\r\n"

    // Borderlands 2 WillowGame/Config/DefaultEngine.ini
    private val engine = "[Engine.Engine]\r\nPhysXLevel=0 ; NVCHANGE_GBX: TSC - Multiple PhysX levels\r\n" +
        "[Engine.DataBaseLogging]\r\nConnectionString=Provider=sqloledb;Data Source=DB-02;Initial Catalog=EngineTaskPerf;Trusted_Connection=Yes\r\n" +
        "[OnlineSubsystem]\r\nIPPolicies=\"ACCEPT;*\"\r\nCaptureResolutionFPS = 30;\r\n"

    private fun get(text: String, section: String, key: String) = IniFormat.read(text, FileOp("set", section, key, ""))

    @Test
    fun anInlineCommentIsNotPartOfTheValue() {
        assertEquals("1", get(video, "POST_PROCESS", "ENABLED"))
        assertEquals("1", get(video, "POST_PROCESS", "FXAA"))
        assertEquals("3", get(video, "POST_PROCESS", "DOF"))
        assertEquals("DEFAULT", get(video, "CAMERA", "MODE"))
        assertEquals("0", get(video, "EFFECTS", "FXAA"))
        assertEquals("5", get(video, "VIDEO", "WORLD_DETAIL"))
        assertEquals("0", get(engine, "Engine.Engine", "PhysXLevel"))
        assertEquals("30", get(engine, "OnlineSubsystem", "CaptureResolutionFPS"))
    }

    @Test
    fun aSemicolonInsideAValueKeepsTheValueWhole() {
        assertEquals(
            "Provider=sqloledb;Data Source=DB-02;Initial Catalog=EngineTaskPerf;Trusted_Connection=Yes",
            get(engine, "Engine.DataBaseLogging", "ConnectionString"),
        )
        assertEquals("\"ACCEPT;*\"", get(engine, "OnlineSubsystem", "IPPolicies"))
        assertEquals("Animation Sets;Flash Movies;Materials", IniFormat.bare("Animation Sets;Flash Movies;Materials"))
        assertEquals("1", IniFormat.bare("1 ; on (1) or off (0)"))
    }

    @Test
    fun writingReplacesOnlyTheValueAndKeepsTheComment() {
        val out = ConfigFormats.applyVerified(
            IniFormat, video,
            listOf(FileOp("set", "VIDEO", "WORLD_DETAIL", "2"), FileOp("set", "POST_PROCESS", "ENABLED", "0")),
        )
        assertEquals(video.replace("WORLD_DETAIL=5\t\t; 0 to 5", "WORLD_DETAIL=2\t\t; 0 to 5").replace("ENABLED=1; on", "ENABLED=0; on"), out)
        val physx = ConfigFormats.applyVerified(IniFormat, engine, listOf(FileOp("set", "Engine.Engine", "PhysXLevel", "1")))
        assertEquals(engine.replace("PhysXLevel=0 ;", "PhysXLevel=1 ;"), physx)
    }

    @Test
    fun aServedValueCarryingTheCommentIsComparedAndWrittenBare() {
        val home = tmp.newFolder()
        val file = File(home, "Documents/Assetto Corsa/cfg/video.ini").apply { parentFile!!.mkdirs() }
        file.writeText(video)
        val ladder = listOf("0 ; on (1) or off (0)", "1 ; on (1) or off (0)")
        val lever = Lever.EngineFile(
            "{documentsPath}/Assetto Corsa/cfg/video.ini", "ini", "default", false,
            listOf(
                FileOp("set", "POST_PROCESS", "FXAA", "0 ; on (1) or off (0)", ladder, "less"),
                FileOp("set", "EFFECTS", "FXAA", "0 ; on (1) or off (0)", ladder, "less"),
            ),
        )
        val count = OptimizeApplier.OpCount()
        val record = OptimizeApplier.applyFile(0, lever, PathRoots(null, null, home), tmp.newFolder(), true, count)!!
        assertEquals(video.replace("FXAA=1 ; on (1) or off (0)", "FXAA=0 ; on (1) or off (0)"), file.readText())
        assertEquals(1, count.applied)
        assertEquals(mapOf(OptimizeApplier.SKIP_NOT_LOWER to 1), count.reasons.toMap())
        assertEquals(0, OptimizeApplier.reverifyFile(record, lever)!!.reset)

        file.writeText(file.readText().replace("MOTION_BLUR=0", "MOTION_BLUR=1"))
        OptimizeReverter.revertFile(record)
        assertEquals(video.replace("MOTION_BLUR=0", "MOTION_BLUR=1"), file.readText())
    }
}
