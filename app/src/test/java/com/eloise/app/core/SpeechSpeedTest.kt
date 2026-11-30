package com.eloise.app.core

import com.eloise.app.core.storage.AppConfigurationState
import com.eloise.app.core.serialization.EloiseJson
import org.junit.Assert.*
import org.junit.Test

class SpeechSpeedTest {
    @Test fun missingStoredSpeedDefaultsToPointNineWithoutResettingOtherSettings() {
        val config=EloiseJson.instance.decodeFromString<AppConfigurationState>("""{"spokenLevel":5,"memoryEnabled":false}""")
        assertEquals(.9f,config.conversationSpeechSpeed(),.001f);assertEquals(5,config.spokenLevel);assertFalse(config.memoryEnabled)
    }
    @Test fun storedSpeedRemainsEffectiveAndRoundTrips() {
        for(speed in listOf(.85f,.9f,1f,1.1f)) {
            val config=AppConfigurationState(defaultSpeechSpeed=speed)
            assertEquals(speed,config.conversationSpeechSpeed(),.001f)
            assertEquals(config,EloiseJson.instance.decodeFromString<AppConfigurationState>(EloiseJson.instance.encodeToString(config)))
        }
    }
    @Test fun invalidAndOutOfRangeValuesAreSafe() {
        assertEquals(.9f,AppConfigurationState(defaultSpeechSpeed=Float.NaN).conversationSpeechSpeed(),.001f)
        assertEquals(.8f,AppConfigurationState(defaultSpeechSpeed=.1f).conversationSpeechSpeed(),.001f)
        assertEquals(1.2f,AppConfigurationState(defaultSpeechSpeed=9f).conversationSpeechSpeed(),.001f)
    }
}
