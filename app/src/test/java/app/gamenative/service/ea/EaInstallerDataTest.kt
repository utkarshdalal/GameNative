package app.gamenative.service.ea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EaInstallerDataTest {

    private val dipXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <DiPManifest version="4.0">
          <gameVersion version="2.1.0.5"/>
          <contentIDs><contentID>1111111</contentID></contentIDs>
          <gameTitles><gameTitle locale="en_US">Example Game</gameTitle></gameTitles>
          <runtime>
            <launcher uid="main">
              <filePath>[HKEY_LOCAL_MACHINE\SOFTWARE\Example\Install Dir]Game\Example.exe</filePath>
              <trial>false</trial>
            </launcher>
          </runtime>
          <touchup>
            <filePath>/Core/ActivationUI.exe</filePath>
            <parameters>/lang {locale}</parameters>
          </touchup>
        </DiPManifest>
    """.trimIndent()

    private val preDipXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <game gameVersion="1.0.4.0" manifestVersion="1.1">
          <executable>
            <filePath>/__Installer/Touchup.exe</filePath>
            <parameters>install -locale {locale} -installPath "{installLocation}"</parameters>
          </executable>
        </game>
    """.trimIndent()

    private fun assertPreDip(data: EaInstallerData?) {
        assertNotNull(data)
        data!!
        assertEquals("1.0.4.0", data.version)
        assertTrue(data.launchers.isEmpty())
        assertNull(data.executable)
        assertEquals("__Installer/Touchup.exe", data.touchupPath)
        assertEquals("install -locale {locale} -installPath \"{installLocation}\"", data.touchupParameters)
        assertTrue(data.contentIds.isEmpty())
    }

    @Test
    fun dipManifest_parsesAsBefore() {
        val data = EaInstallerData.parse(dipXml.toByteArray(Charsets.UTF_8))
        assertNotNull(data)
        data!!
        assertEquals("2.1.0.5", data.version)
        assertEquals("[HKEY_LOCAL_MACHINE\\SOFTWARE\\Example\\Install Dir]Game\\Example.exe", data.executable)
        assertEquals("Core/ActivationUI.exe", data.touchupPath)
        assertEquals(listOf("1111111"), data.contentIds)
        assertEquals("Example Game", data.gameTitle)
    }

    @Test
    fun preDipManifest_parsesTouchupWithoutLauncher() {
        assertPreDip(EaInstallerData.parse(preDipXml.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun preDipManifest_parsesUtf16() {
        assertPreDip(EaInstallerData.parse(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + preDipXml.toByteArray(Charsets.UTF_16LE)))
        assertPreDip(EaInstallerData.parse(preDipXml.toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun preDipManifest_acceptsSingleQuotesAndAnyRootName() {
        val xml = "<manifest manifestVersion='1.0' gameVersion='3.2'><executable><filePath>Setup.exe</filePath></executable></manifest>"
        val data = EaInstallerData.parse(xml.toByteArray())
        assertNotNull(data)
        assertEquals("3.2", data!!.version)
        assertEquals("Setup.exe", data.touchupPath)
        assertNull(data.touchupParameters)
    }

    @Test
    fun preDipManifest_versionOnly() {
        val data = EaInstallerData.parse("<game gameVersion=\"1.0\" manifestVersion=\"1.1\"/>".toByteArray())
        assertNotNull(data)
        assertEquals("1.0", data!!.version)
        assertNull(data.touchupPath)
        assertNull(data.executable)
    }

    @Test
    fun garbage_returnsNull() {
        assertNull(EaInstallerData.parse("not xml at all".toByteArray()))
        assertNull(EaInstallerData.parse("<html><body>Error</body></html>".toByteArray()))
        assertNull(EaInstallerData.parse("<game><executable><filePath></filePath></executable></game>".toByteArray()))
        assertNull(EaInstallerData.parse(byteArrayOf(0xC3.toByte(), 0x28, 0xA0.toByte())))
    }

    @Test
    fun installRefusal_needsALaunchExecutable() {
        val dip = EaInstallerData.parse(dipXml.toByteArray())
        val preDip = EaInstallerData.parse(preDipXml.toByteArray())
        val override = "[HKEY_LOCAL_MACHINE\\SOFTWARE\\Example\\Install Dir]bin_ship\\Game.exe"

        assertNull(EaInstallerData.installRefusal(dip, ""))
        assertNull(EaInstallerData.installRefusal(preDip, override))
        assertNull(EaInstallerData.installRefusal(null, override))
        assertEquals(EaInstallerData.NO_EXECUTABLE, EaInstallerData.installRefusal(preDip, ""))
        assertEquals(EaInstallerData.NO_EXECUTABLE, EaInstallerData.installRefusal(null, " "))
    }
}
