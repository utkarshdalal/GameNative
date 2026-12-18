package com.winlator.xenvironment.components

import org.junit.Assert.assertEquals
import org.junit.Test

class GstFeatureRankTest {
    private val base = BionicProgramLauncherComponent.GST_FEATURE_RANK

    @Test
    fun usesTheAppRanksWhenTheContainerSetsNone() {
        assertEquals(base, BionicProgramLauncherComponent.gstFeatureRank(""))
        assertEquals(base, BionicProgramLauncherComponent.gstFeatureRank(null))
    }

    @Test
    fun putsTheContainerRanksAfterTheAppRanks() {
        assertEquals(
            "$base,ximagesink:3000,openh264dec:MAX",
            BionicProgramLauncherComponent.gstFeatureRank("ximagesink:3000,openh264dec:MAX"),
        )
    }
}
