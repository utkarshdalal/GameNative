package app.gamenative.optimize

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Undo after the game saved the file again, so the keys are taken off one by one rather than from the backup. */
class OptimizeAddedKeyUndoTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var roots: PathRoots

    @Before
    fun setUp() {
        home = tmp.newFolder("home")
        roots = PathRoots(null, null, home)
    }

    private fun ini(text: String?): File = File(home, "Documents/game.ini").apply {
        parentFile!!.mkdirs()
        if (text != null) writeText(text)
    }

    private fun apply(create: Boolean, vararg ops: FileOp): JSONObject =
        OptimizeApplier.applyFile(
            0, Lever.EngineFile("{documentsPath}/game.ini", "ini", "default", create, ops.toList()), roots, tmp.newFolder(), false,
            OptimizeApplier.OpCount(),
        )!!

    @Test
    fun anAddedKeyAndTheSectionItCreatedGoAgain() {
        val file = ini("[Video]\nShadows=3\n")
        val record = apply(false, FileOp("set", "Video", "Grass", "1"), FileOp("set", "Effects", "Bloom", "0"))
        assertEquals("[Video]\nShadows=3\nGrass=1\n\n[Effects]\nBloom=0\n", file.readText())
        file.writeText(file.readText().replace("Shadows=3", "Shadows=2"))
        OptimizeReverter.revertFile(record)
        assertEquals("[Video]\nShadows=2\n", file.readText())
    }

    @Test
    fun aSectionThatWasThereStays() {
        val file = ini("[Video]\nShadows=3\n[Effects]\n")
        val record = apply(false, FileOp("set", "Effects", "Bloom", "0"))
        file.writeText(file.readText().replace("Shadows=3", "Shadows=2"))
        OptimizeReverter.revertFile(record)
        assertEquals("[Video]\nShadows=2\n[Effects]\n", file.readText())
    }

    @Test
    fun aFileTheStepCreatedIsDeletedUnlessTheGameAddedItsOwnKeys() {
        val file = ini(null)
        val record = apply(true, FileOp("set", "S", "k", "1"))
        assertTrue(file.isFile)
        file.writeText(file.readText().replace("k=1", "k=2"))
        OptimizeReverter.revertFile(record)
        assertFalse(file.exists())

        val again = apply(true, FileOp("set", "S", "k", "1"))
        file.writeText(file.readText().replace("k=1", "k=2") + "other=1\n")
        OptimizeReverter.revertFile(again)
        assertEquals("[S]\nother=1\n", file.readText())
    }

    @Test
    fun anEmptySectionIsRemovedWithTheBlankLineAboveIt() {
        assertEquals("a=1\n", IniFormat.removeEmptySection("a=1\n\n[S]\n", "S"))
        assertEquals("a=1\n[T]\nb=2", IniFormat.removeEmptySection("a=1\n\n[S]\n[T]\nb=2", "S"))
        assertEquals("a=1\n\n[S]\nc=3\n", IniFormat.removeEmptySection("a=1\n\n[S]\nc=3\n", "S"))
        assertEquals("", IniFormat.removeEmptySection("[S]\n", "S"))
    }
}
