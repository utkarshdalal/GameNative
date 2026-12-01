package app.gamenative.api

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
