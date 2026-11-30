package com.eloise.app.core

import com.eloise.app.core.audio.SpeechEndpoint
import com.eloise.app.core.audio.TurnPatience
import com.eloise.app.core.provider.WhisperFeatures
import org.junit.Assert.*
import org.junit.Test

class SpeechEndpointTest {
    @Test fun everyPatienceKeepsItsOwnSemanticAndFallbackBoundariesAndResumedSpeechInvalidatesInference() {
        for(patience in TurnPatience.entries) {
            val endpoint=SpeechEndpoint(patience)
            repeat(3){endpoint.accept(FloatArray(1600),true)}
            repeat(patience.checkAfterMs/100-1){endpoint.accept(FloatArray(1600),false)}
            assertFalse(endpoint.shouldCheck());assertFalse(endpoint.canCommit())
            endpoint.accept(FloatArray(1600),false)
            assertTrue(endpoint.shouldCheck());assertFalse(endpoint.mustSubmit())
            repeat((patience.submitAfterMs-patience.checkAfterMs)/100-1){endpoint.accept(FloatArray(1600),false)}
            assertFalse(endpoint.mustSubmit());endpoint.accept(FloatArray(1600),false);assertTrue(endpoint.mustSubmit())
            endpoint.accept(FloatArray(1600),true)
            assertFalse(endpoint.canCommit());assertFalse(endpoint.mustSubmit())
        }
    }
    @Test fun patienceNeverSubmitsPureSilenceOrShortNoiseAndFortyFiveSecondCapStillWorks() {
        for(patience in TurnPatience.entries) {
            val silence=SpeechEndpoint(patience)
            repeat(500){silence.accept(FloatArray(1600),false)}
            assertFalse(silence.canCommit());assertFalse(silence.mustSubmit())
            repeat(2){silence.accept(FloatArray(1600),true)}
            repeat(60){silence.accept(FloatArray(1600),false)}
            assertFalse(silence.canCommit())
            val continuous=SpeechEndpoint(patience)
            repeat(449){continuous.accept(FloatArray(1600),true)}
            assertFalse(continuous.canCommit());continuous.accept(FloatArray(1600),true)
            assertTrue(continuous.mustSubmit());assertTrue(continuous.canCommit())
        }
    }
    @Test fun silenceDoesNotSubmitAndSpeechRequiresATrailingPause() {
        val endpoint = SpeechEndpoint()
        repeat(50) { endpoint.accept(FloatArray(1600)) }
        assertFalse(endpoint.shouldCheck())
        repeat(5) { endpoint.accept(FloatArray(1600) { 0.1f }) }
        repeat(8) { endpoint.accept(FloatArray(1600)) }
        assertFalse(endpoint.shouldCheck())
        endpoint.accept(FloatArray(1600))
        assertTrue(endpoint.shouldCheck())
        assertFalse(endpoint.mustSubmit())
        repeat(16) { endpoint.accept(FloatArray(1600)) }
        assertTrue(endpoint.mustSubmit())
        endpoint.accept(FloatArray(1600) { 0.1f })
        assertFalse(endpoint.shouldCheck())
    }

    @Test fun whisperSilenceProducesFiniteNormalizedFeatures() {
        val features = WhisperFeatures.extract(FloatArray(16000))
        assertEquals(80 * 800, features.size)
        assertTrue(features.all { it.isFinite() })
        assertTrue(features.all { kotlin.math.abs(it + 1.5f) < 0.0001f })
    }
}
