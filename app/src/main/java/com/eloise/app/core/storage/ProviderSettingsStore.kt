package com.eloise.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.eloise.app.core.model.AccentStandard
import com.eloise.app.core.model.CommunicationPreferences
import com.eloise.app.core.provider.CapabilityRoutingConfig
import com.eloise.app.core.provider.ProviderConnection
import com.eloise.app.core.serialization.EloiseJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

private val Context.eloiseDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "eloise_app_preferences"
)

@Serializable
data class AppConfigurationState(
    val connections: List<ProviderConnection> = listOf(ProviderConnection.defaultDeepSeek()),
    val routing: CapabilityRoutingConfig = CapabilityRoutingConfig(),
    val communicationPreferences: CommunicationPreferences = CommunicationPreferences(),
    val preferredAccent: AccentStandard = AccentStandard.US,
    val defaultSpeechSpeed: Float = .9f,
    val ttsService:com.eloise.app.core.provider.TtsService = com.eloise.app.core.provider.TtsService.EDGE,
    val qwenTtsRegion:com.eloise.app.core.provider.QwenTtsRegion = com.eloise.app.core.provider.QwenTtsRegion.BEIJING,
    val conversationAsrMode:com.eloise.app.core.provider.ConversationAsrMode=com.eloise.app.core.provider.ConversationAsrMode.CLOUD,
    val localKokoroVoice: Int = 3,
    val userEnglishNickname: String = "",
    val userProfile: com.eloise.app.core.model.UserProfile? = null,
    val spokenLevel: Int = 2,
    val memoryEnabled: Boolean = true,
    val wordSteeringEnabled:Boolean=true,
    val neuralVadEnabled: Boolean = true,
    val noiseReductionEnabled:Boolean = true,
    val onlyMyVoice:Boolean = false,
    val targetSpeechExtraction:Boolean = false,
    val proximityScreenEnabled: Boolean = true,
    val photoBackgroundEnabled: Boolean = true,
    val selectedCompanionId: String = "eloise",
    val customCharacters: List<com.eloise.app.core.character.CustomCharacter> = emptyList(),
    // Retained only to decode older saved settings.
    val character: com.eloise.app.core.character.CharacterAppearance = com.eloise.app.core.character.CharacterAppearance()
) {
    fun effectiveUserProfile() = userProfile ?: com.eloise.app.core.model.UserProfile(preferredName = userEnglishNickname.take(64).trim())
    fun conversationSpeechSpeed()=defaultSpeechSpeed.takeIf{it.isFinite()}?.coerceIn(.8f,1.2f) ?: .9f
    fun selectedCompanion() = com.eloise.app.core.character.CompanionProfile.resolve(selectedCompanionId,customCharacters)

    fun primaryDeepSeekConnection(): ProviderConnection {
        return connections.firstOrNull { it.id == ProviderConnection.DEFAULT_DEEPSEEK_ID }
            ?: connections.firstOrNull()
            ?: ProviderConnection.defaultDeepSeek()
    }
}

class ProviderSettingsStore(private val dataStore: DataStore<Preferences>) {
    var changeCompanion:(suspend(String,String,suspend()->Unit)->Unit)?=null
    private val updateMutex=kotlinx.coroutines.sync.Mutex()
    constructor(context: Context) : this(context.applicationContext.eloiseDataStore)
    suspend fun strictSnapshot():AppConfigurationState {
        val raw=dataStore.data.first()[KEY_CONFIG_JSON]
        return if(raw.isNullOrBlank())AppConfigurationState() else EloiseJson.instance.decodeFromString<AppConfigurationState>(raw)
    }

    val state: Flow<AppConfigurationState> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_CONFIG_JSON]
        if (raw.isNullOrBlank()) {
            AppConfigurationState()
        } else {
            runCatching {
                EloiseJson.instance.decodeFromString(AppConfigurationState.serializer(), raw)
            }.getOrDefault(AppConfigurationState())
        }
    }

    suspend fun update(transform: (AppConfigurationState) -> AppConfigurationState) {
        updateMutex.lock()
        try {
        val before=strictSnapshot();val after=transform(before)
        val commit:suspend()->Unit={dataStore.edit { prefs ->
            val current = prefs[KEY_CONFIG_JSON]?.let { raw ->
                runCatching {
                    EloiseJson.instance.decodeFromString(AppConfigurationState.serializer(), raw)
                }.getOrNull()
            } ?: AppConfigurationState()
            check(current==before){"设置已变化，请重试"}
            val updated = after
            prefs[KEY_CONFIG_JSON] = EloiseJson.instance.encodeToString(
                AppConfigurationState.serializer(),
                updated
            )
        }}
        val hook=changeCompanion
        if(before.selectedCompanionId!=after.selectedCompanionId && hook!=null)hook(before.selectedCompanionId,after.selectedCompanionId,commit) else commit()
        }finally{updateMutex.unlock()}
    }

    suspend fun setPracticeLevel(level:Int) {
        require(level in 1..6){"练习难度需在 A1–C2 范围内"}
        update{it.copy(spokenLevel=level)}
    }

    suspend fun setUserProfile(profile:com.eloise.app.core.model.UserProfile,expected:com.eloise.app.core.model.UserProfile?=null) {
        val clean=profile.validated()
        update{current->
            check(expected==null || current.effectiveUserProfile()==expected){"个人资料已变化，请重新打开编辑"}
            current.copy(userProfile=clean,userEnglishNickname="")
        }
    }

    /** Serialize a role-owned commit with role changes, without changing provider settings. */
    suspend fun <T> withStableCompanion(expected:String,block:suspend()->T):T {
        updateMutex.lock()
        try {
            check(strictSnapshot().selectedCompanionId==expected){"角色已变化，请重新选择备份"}
            return block()
        }finally{updateMutex.unlock()}
    }

    companion object {
        private val KEY_CONFIG_JSON = stringPreferencesKey("app_configuration_state_v1")
    }
}
