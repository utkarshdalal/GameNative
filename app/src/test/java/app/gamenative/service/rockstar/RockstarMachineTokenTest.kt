package app.gamenative.service.rockstar

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RockstarMachineTokenTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun credentials(machineToken: String) =
        RockstarCredentials("a+b/c==", 0L, "", "", rememberedMachineToken = machineToken)

    @Test
    fun accountWithoutTwoStepSendsAnEmptyMachineToken() {
        assertEquals(
            "ticket=&scAuthToken=a%2Bb%2Fc%3D%3D&platformName=pcros&rememberedMachineToken=",
            RockstarCloudApi.launcherTicketForm(credentials("")),
        )
    }

    @Test
    fun accountWithTwoStepSendsItsMachineToken() {
        assertEquals(
            "ticket=&scAuthToken=a%2Bb%2Fc%3D%3D&platformName=pcros&rememberedMachineToken=m%2Bt%3D",
            RockstarCloudApi.launcherTicketForm(credentials("m+t=")),
        )
    }

    @Test
    fun machineTokenFileFollowsTheAccount() {
        val file = File(folder.root, RockstarConstants.MACHINE_TOKEN_FILE)
        RockstarLaunchSupport.placeMachineToken(folder.root, "m+t=")
        assertEquals("m+t=", file.readText())
        RockstarLaunchSupport.placeMachineToken(folder.root, "")
        assertFalse(file.exists())
    }
}
