package com.eloise.app.core

import com.eloise.app.core.audio.*
import com.eloise.app.core.call.shouldUseProximity
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.AppConfigurationState
import org.junit.Assert.*
import org.junit.Test

class SpeechDetectorTest {
    @Test fun arbitraryChunksKeepExactWindowOrderAndBoundedCarry() {
        val seen=mutableListOf<Float>();var released=0
        val detector=WindowSpeechDetector({frame->assertEquals(256,frame.size);seen+=frame.toList();.9f},{released++})
        val endpoint=SpeechEndpoint();val input=FloatArray(1600){it.toFloat()}
        detector.accept(input.copyOfRange(0,7),endpoint);assertEquals(0,endpoint.elapsedMs)
        detector.accept(input.copyOfRange(7,1077),endpoint);detector.accept(input.copyOfRange(1077,1600),endpoint)
        assertEquals(input.take(1536),seen);assertEquals(96,endpoint.speechMs)
        detector.close();detector.close();assertEquals(1,released)
        assertTrue(runCatching{detector.accept(FloatArray(256),endpoint)}.isFailure)
    }
    @Test fun modelDecisionsReplaceEnergyThresholdAndPreserveStopRules() {
        var probability=.05f
        val detector=WindowSpeechDetector({probability},{})
        val endpoint=SpeechEndpoint()
        repeat(20){detector.accept(FloatArray(256){.2f},endpoint)}
        assertEquals(0,endpoint.speechMs);assertFalse(endpoint.shouldCheck())
        probability=.9f
        repeat(20){detector.accept(FloatArray(256){.0001f},endpoint)}
        assertEquals(320,endpoint.speechMs)
        probability=.1f
        repeat(57){detector.accept(FloatArray(256){.2f},endpoint)}
        assertTrue(endpoint.shouldCheck());assertFalse(endpoint.mustSubmit())
        repeat(100){detector.accept(FloatArray(256){.2f},endpoint)}
        assertTrue(endpoint.mustSubmit());detector.close()
    }
    @Test fun badInferenceFallsBackOnceWithoutLosingSamplesOrThrowingIntoRecorder() {
        var released=0;var calls=0
        val detector=WindowSpeechDetector({calls++;if(calls==1).9f else error("Model error")},{released++})
        val endpoint=SpeechEndpoint()
        detector.accept(FloatArray(1600){.1f},endpoint)
        assertEquals("RMS",detector.engine);assertNotNull(detector.fallbackReason)
        assertEquals(100,endpoint.elapsedMs);assertEquals(1,released)
        detector.accept(FloatArray(1600){.1f},endpoint);assertEquals(200,endpoint.elapsedMs)
        detector.close();assertEquals(1,released);assertEquals(2,calls)
    }
    @Test fun nonFiniteProbabilityAndMissingNativeBindingUseHonestFallback() {
        for(value in listOf(Float.NaN,Float.POSITIVE_INFINITY,-.1f,1.1f)) {
            val detector=WindowSpeechDetector({value},{})
            detector.accept(FloatArray(256),SpeechEndpoint());assertEquals("RMS",detector.engine);detector.close()
        }
        val detector=WindowSpeechDetector({throw UnsatisfiedLinkError("Unavailable")},{})
        detector.accept(FloatArray(256),SpeechEndpoint());assertEquals("RMS",detector.engine);detector.close()
    }
    @Test fun proximityRequiresActiveCallEnabledSettingSupportedSensorAndEarpiece() {
        assertTrue(shouldUseProximity(true,true,1,true))
        assertFalse(shouldUseProximity(false,true,1,true));assertFalse(shouldUseProximity(true,false,1,true))
        assertFalse(shouldUseProximity(true,true,1,false));assertFalse(shouldUseProximity(true,true,2,true))
        assertFalse(shouldUseProximity(true,true,7,true));assertFalse(shouldUseProximity(true,true,null,true))
        val old=EloiseJson.instance.decodeFromString<AppConfigurationState>("""{"spokenLevel":4}""")
        assertTrue(old.neuralVadEnabled);assertTrue(old.proximityScreenEnabled);assertEquals(4,old.spokenLevel)
    }
}
