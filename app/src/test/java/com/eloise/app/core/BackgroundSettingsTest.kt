package com.eloise.app.core

import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.AppConfigurationState
import org.junit.Assert.*
import org.junit.Test

class BackgroundSettingsTest {
    @Test fun olderSettingsDefaultToPhotoWithoutResettingLearningAndVoicePreferences() {
        val config = EloiseJson.instance.decodeFromString<AppConfigurationState>(
            """{"spokenLevel":5,"memoryEnabled":false,"defaultSpeechSpeed":1.1,"localKokoroVoice":21}""")
        assertTrue(config.photoBackgroundEnabled)
        assertEquals("Eloise",config.selectedCompanion().displayName)
        assertEquals(5,config.spokenLevel)
        assertFalse(config.memoryEnabled)
        assertEquals(1.1f,config.defaultSpeechSpeed,.001f)
        assertEquals(21,config.localKokoroVoice)
    }

    @Test fun selectedCompanionSurvivesSerializationWithoutChangingOtherSettings() {
        val before = AppConfigurationState(spokenLevel=5,defaultSpeechSpeed=1.1f,memoryEnabled=false)
        for((id,name) in listOf("ursula" to "Ursula","ikeda" to "Ikeda","aurora" to "Aurora")) {
            val selected = before.copy(selectedCompanionId=id)
            val restored = EloiseJson.instance.decodeFromString<AppConfigurationState>(EloiseJson.instance.encodeToString(selected))
            assertEquals(selected,restored)
            assertEquals(name,restored.selectedCompanion().displayName)
            assertEquals(before,restored.copy(selectedCompanionId="eloise"))
        }
    }

    @Test fun unknownCompanionFallsBackToTheBundledDefault() {
        val restored = EloiseJson.instance.decodeFromString<AppConfigurationState>("""{"selectedCompanionId":"removed-profile","spokenLevel":4}""")
        assertEquals("eloise",restored.selectedCompanion().id)
        assertEquals(4,restored.spokenLevel)
    }
    @Test fun retiredAppearanceDoesNotBreakUpgradeOrPersistedBackgroundChoice() {
        val legacy = EloiseJson.instance.decodeFromString<AppConfigurationState>(
            """{"character":{"name":"Weekend","shirtColor":4294967295,"hairColor":4281874483,"animated":false},"spokenLevel":4}""")
        val saved = legacy.copy(photoBackgroundEnabled=false)
        val restored = EloiseJson.instance.decodeFromString<AppConfigurationState>(EloiseJson.instance.encodeToString(saved))
        assertFalse(restored.photoBackgroundEnabled)
        assertEquals("Weekend",restored.character.name)
        assertEquals(4,restored.spokenLevel)
        assertEquals(saved,restored)
    }
}
