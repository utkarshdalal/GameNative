package app.gamenative.api

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeMapApiTest {

    @Test
    fun `a reply without extensions accepts none`() {
        assertNull(CodeMapApi.extensionsOf(JSONObject("""{"id":1,"key":"k","indirectBranches":3}""")))
        assertNull(CodeMapApi.extensionsOf(JSONObject("""{"id":1,"key":"k","extensions":null}""")))
    }

    @Test
    fun `reads the accepted kinds as a mask or as a list`() {
        assertEquals(6, CodeMapApi.extensionsOf(JSONObject("""{"key":"k","extensions":6}""")))
        assertEquals(0, CodeMapApi.extensionsOf(JSONObject("""{"key":"k","extensions":0}""")))
        assertEquals(6, CodeMapApi.extensionsOf(JSONObject("""{"key":"k","extensions":[2,3]}""")))
        assertEquals(4, CodeMapApi.extensionsOf(JSONObject("""{"key":"k","extensions":[3,0,40]}""")))
        assertEquals(7, CodeMapApi.extensionsOf(JSONObject("""{"key":"k","extensions":7}""")))
        assertEquals(7, CodeMapApi.extensionsOf(JSONObject("""{"key":"k","extensions":[1,2,3]}""")))
    }

    @Test
    fun `capture options are read as strings and are null when not sent`() {
        assertNull(CodeMapApi.captureOptionsOf(JSONObject("""{"key":"k","extensions":6}""")))
        assertNull(CodeMapApi.captureOptionsOf(JSONObject("""{"key":"k","captureOptions":null}""")))
        assertNull(CodeMapApi.captureOptionsOf(JSONObject("""{"key":"k","captureOptions":[1]}""")))
        assertEquals(
            mapOf("FEX_CODEMAPA" to "1", "FEX_CODEMAPB" to "x", "FEX_CODEMAPC" to "true"),
            CodeMapApi.captureOptionsOf(JSONObject("""{"key":"k","captureOptions":{"FEX_CODEMAPA":1,"FEX_CODEMAPB":"x","FEX_CODEMAPC":true,"FEX_CODEMAPD":{}}}""")),
        )
    }

    @Test
    fun `only a boolean true asks for a full capture`() {
        assertTrue(CodeMapApi.fullCaptureOf(JSONObject("""{"key":"k","fullCapture":true}""")))
        assertFalse(CodeMapApi.fullCaptureOf(JSONObject("""{"key":"k"}""")))
        assertFalse(CodeMapApi.fullCaptureOf(JSONObject("""{"key":"k","fullCapture":false}""")))
        assertFalse(CodeMapApi.fullCaptureOf(JSONObject("""{"key":"k","fullCapture":null}""")))
        assertFalse(CodeMapApi.fullCaptureOf(JSONObject("""{"key":"k","fullCapture":"true"}""")))
        assertFalse(CodeMapApi.fullCaptureOf(JSONObject("""{"key":"k","fullCapture":1}""")))
    }
}
