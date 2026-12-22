package com.fenyx.jtv.player

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioEnhancerTest {
    @Test fun autoVolumeUsesTheCompressorFromAndroid9() {
        assertEquals(AudioEnhancer.Mode.COMPRESSOR, AudioEnhancer.mode(normalize = true, sdk = 28))
        assertEquals(AudioEnhancer.Mode.COMPRESSOR, AudioEnhancer.mode(normalize = true, sdk = 36))
    }

    @Test fun olderAndroidGetsTheLoudnessLift() {
        assertEquals(AudioEnhancer.Mode.LIFT, AudioEnhancer.mode(normalize = true, sdk = 27))
    }

    @Test fun autoVolumeOffKeepsOnlyTheSilentKick() {
        assertEquals(AudioEnhancer.Mode.OFF, AudioEnhancer.mode(normalize = false, sdk = 36))
    }
}
