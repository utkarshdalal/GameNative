package app.gamenative.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HelperVersionsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val hash = "a".repeat(64)

    private fun list(vararg releases: String) =
        """{"rgschost":{"releases":[${releases.joinToString(",")}],"socialClubVerified":"2.4.0.320"},"other":{"releases":[]}}"""

    private fun release(version: String, minApp: Int = 0, sha256: String = hash) =
        """{"version":"$version","sha256":"$sha256","minApp":$minApp}"""

    @Test fun picksTheNewestBuildThisAppMayRun() {
        val json = list(
            release("20270101"), release("20270101.2"), release("20270101.10", minApp = 31),
            release("20270301", sha256 = "short"), release("20261211"), release("not-a-version"),
        )
        val entry = HelperVersions.parse(json, "rgschost", 30, "20261211")
        assertEquals(HelperVersions.Release("20270101.2", hash), entry.release)
        assertEquals("2.4.0.320", entry.settings["socialClubVerified"])
        assertEquals("20270101.10", HelperVersions.parse(json, "rgschost", 31, "20261211").release?.version)
    }

    @Test fun offersNothingAtOrBelowTheCompiledBuild() {
        val entry = HelperVersions.parse(list(release("20261211"), release("20261126.2")), "rgschost", 30, "20261211")
        assertNull(entry.release)
        assertEquals("2.4.0.320", entry.settings["socialClubVerified"])
    }

    @Test fun anUnreadableAnswerOffersNothing() {
        for (json in listOf("", "[]", "{\"rgschost\":7}", "{\"rgschost\":{\"releases\":{}}}", list(release("20270101")).dropLast(3))) {
            val entry = HelperVersions.parse(json, "rgschost", 30, "20261211")
            assertNull(json, entry.release)
        }
        assertNull(HelperVersions.parse(list(release("20270101")), "missing", 30, "20261211").release)
    }

    @Test fun readsTheKeptAnswerAndHashesFiles() {
        val files = temporary.newFolder()
        assertNull(HelperVersions.read(files, "rgschost", 30, "20261211").release)
        File(files, HelperVersions.FILE).writeText(list(release("20270101")))
        assertEquals("20270101", HelperVersions.read(files, "rgschost", 30, "20261211").release?.version)
        val file = File(files, "abc").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", HelperVersions.sha256(file))
    }

    @Test fun anArchiveThatDoesNotMatchItsHashIsDeleted() {
        val archive = File(temporary.newFolder(), "rgschost-20270101.tzst").apply { writeText("abc") }
        assertEquals(archive, HelperVersions.checked(archive, null))
        assertEquals(archive, HelperVersions.checked(archive, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
        assertThrows(IllegalStateException::class.java) { HelperVersions.checked(archive, hash) }
        assertFalse(archive.exists())
    }

    @Test fun aReleaseWithAnUnreadableMinimumAppVersionIsNotOffered() {
        val json = """{"rgschost":{"releases":[
            {"version":"20270103","sha256":"$hash","minApp":"soon"},
            {"version":"20270102","sha256":"$hash","minApp":-1},
            {"version":"20270101","sha256":"$hash"}],"socialClubVerified":null}}"""
        val entry = HelperVersions.parse(json, "rgschost", 30, "20261211")
        assertEquals("20270101", entry.release?.version)
        assertNull(entry.settings["socialClubVerified"])
    }
}
