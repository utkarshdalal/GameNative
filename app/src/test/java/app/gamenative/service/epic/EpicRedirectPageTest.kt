package app.gamenative.service.epic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpicRedirectPageTest {

    private fun corrective(action: String) =
        """{"errorCode":"errors.com.epicgames.oauth.corrective_action_required","message":"Corrective action is required to continue.",""" +
            """"metadata":{"correctiveAction":"$action","continuation":"ac903517"},"correlationId":"da0c72e0"}"""

    @Test
    fun `page with an authorization code`() {
        val page = EpicRedirectPage.parse("""{"redirectUrl":"https://localhost/launcher/authorized?code=abc","authorizationCode":"abc","sid":null}""")
        assertEquals("abc", page?.authorizationCode)
        assertNull(page?.correctiveAction)
    }

    @Test
    fun `pending license agreement and privacy policy can be accepted`() {
        val eula = EpicRedirectPage.parse(corrective("EULA_ACCEPTANCE"))
        assertEquals("EULA_ACCEPTANCE", eula?.correctiveAction)
        assertEquals("ac903517", eula?.continuation)
        assertEquals("acceptEula", eula?.acceptEndpoint)
        assertEquals("acceptPrivacyPolicy", EpicRedirectPage.parse(corrective("PRIVACY_POLICY_ACCEPTANCE"))?.acceptEndpoint)
    }

    @Test
    fun `text around the JSON is ignored`() {
        val page = EpicRedirectPage.parse("Pretty print\n" + corrective("EULA_ACCEPTANCE") + "\n")
        assertEquals("acceptEula", page?.acceptEndpoint)
    }

    @Test
    fun `account service error shape`() {
        val page = EpicRedirectPage.parse(
            """{"errorCode":"errors.com.epicgames.oauth.corrective_action_required","errorMessage":"x","continuation":"c1","correctiveAction":"PRIVACY_POLICY_ACCEPTANCE"}""",
        )
        assertEquals("acceptPrivacyPolicy", page?.acceptEndpoint)
        assertEquals("c1", page?.continuation)
    }

    @Test
    fun `other steps have no accept endpoint`() {
        val page = EpicRedirectPage.parse(corrective("DATE_OF_BIRTH"))
        assertEquals("DATE_OF_BIRTH", page?.correctiveAction)
        assertNull(page?.acceptEndpoint)
    }

    @Test
    fun `null authorization code is not a code`() {
        assertNull(EpicRedirectPage.parse("""{"authorizationCode":null}"""))
    }

    @Test
    fun `other pages are not handled`() {
        assertNull(EpicRedirectPage.parse(null))
        assertNull(EpicRedirectPage.parse(""))
        assertNull(EpicRedirectPage.parse("Sign in"))
        assertNull(EpicRedirectPage.parse("""{"errorCode":"errors.com.epicgames.account.invalid_client"}"""))
    }
}
