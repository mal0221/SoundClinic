package com.soundclinic.dsp

import org.junit.Assert.assertTrue
import org.junit.Test

class DspModuleTest {
    @Test
    fun `DspModule returns valid default AnalysisConfig`() {
        val cfg = DspModule.defaultConfig()
        assertTrue(cfg.harmonyWarnCents < cfg.harmonyCritCents)
    }
}
