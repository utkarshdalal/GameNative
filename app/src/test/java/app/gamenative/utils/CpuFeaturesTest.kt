package app.gamenative.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuFeaturesTest {
    private val v80 = "Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 cpuid"
    private val v82 = "Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp"

    private fun cpuInfo(vararg features: String) = features.withIndex().joinToString("\n\n") { (i, f) ->
        "processor\t: $i\nBogoMIPS\t: 38.40\n$f\nCPU implementer\t: 0x41\nCPU part\t: 0xd07"
    } + "\n\nHardware\t: Test\n"

    @Test fun tegraX1HasNoLse() {
        assertFalse(CpuFeatures.hasLseAtomics(cpuInfo(v80, v80, v80, v80)))
    }

    @Test fun armV82HasLse() {
        assertTrue(CpuFeatures.hasLseAtomics(cpuInfo(v82, v82)))
    }

    @Test fun oneCoreWithoutLseIsEnough() {
        assertFalse(CpuFeatures.hasLseAtomics(cpuInfo(v82, v80)))
    }

    @Test fun noFeatureListCountsAsLse() {
        assertTrue(CpuFeatures.hasLseAtomics(""))
        assertTrue(CpuFeatures.hasLseAtomics("processor\t: 0\nflags\t\t: fpu vme sse2\n"))
    }
}
