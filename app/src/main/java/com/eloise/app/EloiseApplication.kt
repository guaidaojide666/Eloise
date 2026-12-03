package com.eloise.app

import android.app.Application
import com.eloise.app.core.audio.StreamingVoicePlayer
import com.eloise.app.core.audio.WavRecorder
import com.eloise.app.core.pipeline.BoundedAudioQueue
import com.eloise.app.core.pipeline.VoiceConversationCoordinator
import com.eloise.app.core.pipeline.RealtimeChatController
import com.eloise.app.core.provider.LocalVoiceServices
import com.eloise.app.core.provider.CredentialStore
import com.eloise.app.core.provider.DeepSeekAsrAdapter
import com.eloise.app.core.provider.DeepSeekChatAdapter
import com.eloise.app.core.provider.EdgeTtsAdapter
import com.eloise.app.core.provider.ModelPackManager
import com.eloise.app.core.provider.ProviderDraftVerifier
import com.eloise.app.core.provider.TinkCredentialVault
import com.eloise.app.core.storage.AppConfigurationState
import com.eloise.app.core.storage.BackupManager
import com.eloise.app.core.storage.EloiseDatabase
import com.eloise.app.core.storage.ProviderSettingsStore
import com.eloise.app.core.storage.RoomTransactionalLearningStore
import com.eloise.app.core.telemetry.AndroidElapsedRealtimeClock
import com.eloise.app.core.telemetry.TurnTelemetryTracker
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import androidx.room.withTransaction
import okhttp3.OkHttpClient

class EloiseAppContainer(private val application: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    val companionSpaces=com.eloise.app.core.storage.CompanionSpaces(application.filesDir)
    private val _spacesReady=kotlinx.coroutines.flow.MutableStateFlow(false)
    val spacesReady=_spacesReady.asStateFlow()
    private val _spacesIssue=kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val spacesIssue=_spacesIssue.asStateFlow()
    private val _switchingCompanion=kotlinx.coroutines.flow.MutableStateFlow(false)
    val switchingCompanion=_switchingCompanion.asStateFlow()
    val credentialStore: CredentialStore = TinkCredentialVault(application)
    val settingsStore: ProviderSettingsStore = ProviderSettingsStore(application)
    val studyTime = com.eloise.app.core.storage.ConversationStudyStore(application)
    val studyRecorder = com.eloise.app.core.learning.ConversationStudyRecorder(appScope, studyTime,
        com.eloise.app.core.learning.ConversationStudyClock(android.os.SystemClock::elapsedRealtime))
    val database: EloiseDatabase = EloiseDatabase.build(application)

    val liveConfig: StateFlow<AppConfigurationState> = settingsStore.state.stateIn(
        scope = appScope,
        started = SharingStarted.Eagerly,
        initialValue = AppConfigurationState()
    )

    val backupManager: BackupManager = BackupManager(
        store = RoomTransactionalLearningStore(database){companionSpaces.legacyOwner}
    )

    val modelPackManager: ModelPackManager = ModelPackManager(
        packsRootDir = File(application.filesDir, "model_packs"),
        httpClient = httpClient
    )

    val draftVerifier: ProviderDraftVerifier = ProviderDraftVerifier(
        httpClient = httpClient,
        clock = AndroidElapsedRealtimeClock
    )

    val telemetryTracker: TurnTelemetryTracker = TurnTelemetryTracker(
        clock = AndroidElapsedRealtimeClock
    )

    private val baseUrlReader: () -> String = {
        liveConfig.value.primaryDeepSeekConnection().baseUrl
    }

    private val apiKeyReader: suspend () -> String = {
        val alias = liveConfig.value.primaryDeepSeekConnection().credentialAlias
        credentialStore.getSecret(alias).orEmpty()
    }

    val chatAdapter = DeepSeekChatAdapter(
        httpClient = httpClient,
        baseUrlProvider = baseUrlReader,
        apiKeyProvider = apiKeyReader
    )

    val asrAdapter = DeepSeekAsrAdapter(
        httpClient = httpClient,
        baseUrlProvider = baseUrlReader,
        apiKeyProvider = apiKeyReader
    )

    val ttsAdapter = com.eloise.app.core.provider.RoutedTtsProtocol(EdgeTtsAdapter(httpClient,File(application.cacheDir,"edge_tts")),
        httpClient,File(application.cacheDir,"external_tts"),{liveConfig.value},credentialStore)
    val targetSpeechExtractor=com.eloise.app.core.audio.NativeTargetSpeechExtractor(modelPackManager,File(application.cacheDir,"target-speech"))
    val speechProtection=com.eloise.app.core.audio.SpeechInputProtection(
        com.eloise.app.core.audio.NativeSpeechProtection(application.assets,modelPackManager,targetSpeechExtractor),credentialStore,
        {liveConfig.value.noiseReductionEnabled},{liveConfig.value.noiseReductionEnabled && liveConfig.value.onlyMyVoice},
        File(application.cacheDir,"speech-input-clean"),File(application.filesDir,"utterance_recordings"),
        extractionEnabled={liveConfig.value.targetSpeechExtraction})
    val characters = com.eloise.app.core.character.CharacterRepository(File(application.filesDir,"characters"),settingsStore)
    private val conversationPreset by lazy {
        application.assets.open("prompts/conversation_preset.txt").bufferedReader(Charsets.UTF_8).use{it.readText().removePrefix("\uFEFF").trim()}
    }
    suspend fun verifyConversationDraft(draft:com.eloise.app.core.provider.ProviderConnectionDraft):com.eloise.app.core.provider.DraftVerificationReport {
        val chat=draftVerifier.probeChat(draft)
        val asr=draftVerifier.probeAsr(draft)
        val start=android.os.SystemClock.elapsedRealtime()
        val result=try {
            ttsAdapter.synthesizeCachedWav("Hello. This is a voice check.",liveConfig.value.selectedCompanion().voiceId)
            com.eloise.app.core.provider.CapabilityProbeResult(liveConfig.value.ttsService.label,true,"",android.os.SystemClock.elapsedRealtime()-start,null,"角色语音正常")
        }catch(c:kotlinx.coroutines.CancellationException){throw c}catch(_:Exception){
            com.eloise.app.core.provider.CapabilityProbeResult(liveConfig.value.ttsService.label,false,"",android.os.SystemClock.elapsedRealtime()-start,null,"请到语音合成设置检查当前服务")
        }
        return com.eloise.app.core.provider.DraftVerificationReport(com.eloise.app.core.provider.UrlNormalizer.normalizeBaseUrl(draft.rawBaseUrl,draft.providerType),chat,asr,result)
    }

    val audioQueue = BoundedAudioQueue(maxBufferedDurationMs = 20_000L)
    val voicePlayer = StreamingVoicePlayer(queue = audioQueue)
    val wavRecorder = WavRecorder(
        recordingsDir = File(application.filesDir, "utterance_recordings"),
        scope = appScope,
        noiseSuppressionEnabled = {liveConfig.value.noiseReductionEnabled}
    )

    val localVoices = LocalVoiceServices(modelPackManager, File(application.cacheDir, "local_tts"),
        kokoroVoice = { liveConfig.value.localKokoroVoice })

    val pronunciationEvaluator = com.eloise.app.core.provider.OnnxPronunciationEvaluator(application)
    val learningRepository = com.eloise.app.core.learning.LearningRepository(database, application)
    val wordbooks=com.eloise.app.core.learning.WordbookRepository(File(application.filesDir,"wordbooks"),
        {path->application.assets.open(path).bufferedReader().use{it.readText()}})
    val wordbookBrowsing=com.eloise.app.core.learning.WordbookBrowseStore(File(application.filesDir,"wordbooks"))
    val wordDictionary=com.eloise.app.core.learning.BundledWordDictionary(readAsset={path->application.assets.open(path).bufferedReader().use{it.readText()}})
    val dailyPractice = com.eloise.app.core.learning.DailyPracticeStore(File(application.filesDir,"daily_practice"))
    private val memoryStores=java.util.concurrent.ConcurrentHashMap<String,com.eloise.app.core.learning.MemoryRepository>()
    val memoryRepository get()=companionSpaces.role.value.let{id->memoryStores.getOrPut(id){
        com.eloise.app.core.learning.MemoryRepository(database,role=kotlinx.coroutines.flow.MutableStateFlow(id),
            legacyOwner={companionSpaces.legacyOwner},ready=companionSpaces::awaitReady)}}
    val memoryExtractor = com.eloise.app.core.learning.MemoryExtractor(chatAdapter){liveConfig.value.primaryDeepSeekConnection().defaultChatModel}
    val wordSteering = com.eloise.app.core.learning.WordSteeringEngine(learningRepository::dueWords,{liveConfig.value.wordSteeringEnabled})
    val guidedLesson = com.eloise.app.core.learning.GuidedLessonController(appScope,learningRepository::lessonMatcher,
        {report->database.lessonReportDao().upsert(listOf(com.eloise.app.core.storage.LessonReportEntity.from(report)))},application.filesDir,
        checkpoint=com.eloise.app.core.learning.LessonCheckpointStore(File(application.filesDir,"lesson_checkpoint")))
    val lessonGenerator = com.eloise.app.core.learning.LessonGenerator(chatAdapter){liveConfig.value.primaryDeepSeekConnection().defaultChatModel}
    val coaching = com.eloise.app.core.learning.AsyncCoachingSidecar(appScope, chatAdapter,
        { liveConfig.value.primaryDeepSeekConnection().defaultChatModel }, { guidedLesson.active.value?.plan?.level ?: liveConfig.value.spokenLevel },
        onResult=guidedLesson::coachingReady)
    val messageMeanings = com.eloise.app.core.learning.MessageMeaningService(chatAdapter,model={liveConfig.value.primaryDeepSeekConnection().defaultChatModel})
    val recapAdvice = com.eloise.app.core.learning.ChatRecapAdviceService(chatAdapter,model={liveConfig.value.primaryDeepSeekConnection().defaultChatModel})
    val sessionOverviews=com.eloise.app.core.context.SessionOverviewService(chatAdapter,model={liveConfig.value.primaryDeepSeekConnection().defaultChatModel})
    val conversationPractice = com.eloise.app.core.learning.ConversationPractice(chatAdapter,asrAdapter,
        { liveConfig.value.primaryDeepSeekConnection().defaultChatModel }, { guidedLesson.active.value?.plan?.level ?: liveConfig.value.spokenLevel })
    val practiceRecorder = WavRecorder(File(application.filesDir,"practice_recordings"),appScope)
    fun createSentencePractice(sentence:com.eloise.app.core.storage.FavoriteSentenceEntity,mode:com.eloise.app.core.learning.SentencePracticeMode):com.eloise.app.core.learning.FavoriteSentencePractice {
        val files=com.eloise.app.core.learning.WordPracticeFiles(File(application.cacheDir,"sentence_practice"),emptyList())
        val recorder=WavRecorder(files.directory,appScope)
        var playbackGeneration:Long?=null
        return com.eloise.app.core.learning.FavoriteSentencePractice(sentence,mode,files,appScope,
            capture=object:com.eloise.app.core.learning.WordPracticeCapture {
                override suspend fun start()=recorder.startRecording("attempts",java.util.UUID.randomUUID().toString()).getOrThrow()
                override suspend fun stop()=recorder.stopRecording().getOrThrow().wavFile
                override suspend fun cancel(){recorder.cancelRecording()}
            },prepare={
                check(!phoneCalls.state.value.active && !phoneCalls.state.value.ending){"请先结束通话再练习"}
                check(guidedLesson.active.value?.phase !in setOf(com.eloise.app.core.learning.LessonPhase.ACTIVE,com.eloise.app.core.learning.LessonPhase.FINAL_REPLY)){"请先结束当前课程再练习"}
                realtimeChat.stopAndJoin();voiceCoordinator.interruptActiveTurn("sentence_practice")
            },inspect={wav->com.eloise.app.core.learning.FavoritePracticeAudio.inspect(wav,com.eloise.app.core.audio.TenVadFactory.create(application.assets,true))},
            recognize={wav->if(modelPackManager.installedDirectory(com.eloise.app.core.provider.ModelPackCatalog.ZIPFORMER_STREAMING_ASR)==null)null else localVoices.asr(asrAdapter).transcribeWavFile(wav).text},
            evaluate={wav,text->pronunciationEvaluator.evaluate(wav,text,com.eloise.app.core.model.AccentStandard.US)},
            persist=learningRepository::saveSentencePractice,
            reference={text,speed->ttsAdapter.synthesizeCachedWav(text,"en-US-AvaNeural",speed)},
            play={wav,valid->voiceCoordinator.playLocalAudio(wav.path,valid){playbackGeneration=it};voicePlayer.isBusy.first{!it || !valid()}},
            stopAudio={if(playbackGeneration==voiceCoordinator.turnLifecycle.currentGenerationId && !phoneCalls.state.value.active && !phoneCalls.state.value.ending)voicePlayer.interruptAsync()})
    }
    fun createWordPractice(target:com.eloise.app.core.learning.WordPracticeTarget,
        phone:Boolean=false):com.eloise.app.core.learning.WordPronunciationPractice {
        val files=com.eloise.app.core.learning.WordPracticeFiles(File(application.cacheDir,"word_practice"),
            listOf(File(application.filesDir,"utterance_recordings"),File(application.filesDir,"practice_recordings")))
        val recorder=WavRecorder(files.directory,appScope)
        val conversation=if(phone)callConversation else voiceCoordinator
        var playbackGeneration:Long?=null
        return com.eloise.app.core.learning.WordPronunciationPractice(target,files,appScope,appScope,
            capture=object:com.eloise.app.core.learning.WordPracticeCapture {
                override suspend fun start()=recorder.startRecording("attempts",java.util.UUID.randomUUID().toString()).getOrThrow()
                override suspend fun stop()=recorder.stopRecording().getOrThrow().wavFile
                override suspend fun cancel(){recorder.cancelRecording()}
            },prepare={
                check(!phoneCalls.state.value.active && !phoneCalls.state.value.ending){"请先结束通话再练习"}
                realtimeChat.stopAndJoin();conversation.interruptActiveTurn("word_practice")
            },recognize={wav->
                if(modelPackManager.installedDirectory(com.eloise.app.core.provider.ModelPackCatalog.ZIPFORMER_STREAMING_ASR)==null)null
                else localVoices.asr(asrAdapter).transcribeWavFile(wav).text
            },evaluate={wav,text->pronunciationEvaluator.evaluate(wav,text,com.eloise.app.core.model.AccentStandard.US)},
            reference={text,speed->ttsAdapter.synthesizeCachedWav(text,"en-US-AvaNeural",speed)},
            play={wav,valid->
                conversation.playLocalAudio(wav.path,valid){playbackGeneration=it}
                voicePlayer.isBusy.first{!it || !valid()}
            },stopAudio={
                if(playbackGeneration==conversation.turnLifecycle.currentGenerationId && !phoneCalls.state.value.active && !phoneCalls.state.value.ending)
                    voicePlayer.interruptAsync()
            })
    }
    private val recordingRoots=listOf(File(application.filesDir,"utterance_recordings"),File(application.filesDir,"practice_recordings"))
    val chatSessions=com.eloise.app.core.storage.CompanionChatStorage(companionSpaces,recordingRoots)
    val chatBackups = com.eloise.app.core.storage.ChatBackupRepository(application.filesDir,File(application.cacheDir,"chat_backups"))
    private val histories=java.util.concurrent.ConcurrentHashMap<String,com.eloise.app.core.storage.ChatHistoryRepository>()
    private fun historyFor(id:String)=histories.getOrPut(id){com.eloise.app.core.storage.ChatHistoryRepository(
        File(application.filesDir,"unused-history"),recordingRoots,companionId=id,ready=companionSpaces::awaitReady,
        directoryProvider={companionSpaces.directory(id,"chat_history")})}
    val chatHistory get()=historyFor(companionSpaces.role.value)
    private val historyBackupStores=java.util.concurrent.ConcurrentHashMap<String,com.eloise.app.core.storage.ChatHistoryBackupRepository>()
    val historyBackups get()=companionSpaces.role.value.let{id->historyBackupStores.getOrPut(id){
        com.eloise.app.core.storage.ChatHistoryBackupRepository(historyFor(id),chatBackups,application.filesDir,
            File(application.cacheDir,"history_backups/"+com.eloise.app.core.serialization.Hashing.sha256Hex(id)))}}

    private fun createConversation(phone: Boolean = false) = VoiceConversationCoordinator(
        contextOwnerProvider={liveConfig.value.selectedCompanion().id},
        contextSummaryAllowed=!phone,
        validateContextConfiguration={check(apiKeyReader().isNotBlank()){"请先配置聊天 API Key"}},
        teachingModeAllowed = !phone,
        sessionStore = if(phone) null else chatSessions,
        historyProvider = if(phone)null else ({id->historyFor(id ?: companionSpaces.role.value)}),
        appScope = appScope,
        chatProtocol = chatAdapter,
        asrProtocol = com.eloise.app.core.provider.ConversationAsr(asrAdapter,localVoices.asr(asrAdapter,allowCloudFallback=false)){liveConfig.value.conversationAsrMode},
        ttsProtocol = ttsAdapter,
        audioQueue = audioQueue,
        voicePlayer = voicePlayer,
        telemetryTracker = telemetryTracker,
        modelProvider = { liveConfig.value.primaryDeepSeekConnection().defaultChatModel },
        voiceIdProvider = { liveConfig.value.selectedCompanion().voiceId },
        speedProvider = { liveConfig.value.conversationSpeechSpeed() },
        preferencesProvider = { liveConfig.value.communicationPreferences },
        companionNameProvider = { liveConfig.value.selectedCompanion().displayName },
        companionSettingProvider = { liveConfig.value.selectedCompanion().let{it.description+"\n"+it.setting} },
        conversationPresetProvider = { conversationPreset },
        userProfileProvider = { liveConfig.value.effectiveUserProfile() },
        prepareRecognitionAudio = speechProtection::prepare,
        discardUnsentRecording={file->
            val root=File(application.filesDir,"utterance_recordings").canonicalFile.toPath()
            val path=file.canonicalFile.toPath()
            if(path.startsWith(root) && path!=root && file.isFile)check(file.delete()){"无法清理未发送录音"}
        },
        analyzePhonemes = localVoices::phonemes,
        assessPronunciation = { wav, text -> pronunciationEvaluator.evaluate(wav, text) },
        pendingAssistance = if(phone) ({ false }) else coaching::consumePromptedSpeech,
        englishLevelProvider = { liveConfig.value.spokenLevel },
        memoryProvider = { memoryRepository.context(liveConfig.value.memoryEnabled) },
        wordSteering = if(phone) com.eloise.app.core.learning.WordSteeringEngine(learningRepository::dueWords,{liveConfig.value.wordSteeringEnabled}) else wordSteering,
        lessonGuidance = guidedLesson::guidance,
        onLessonTurn = guidedLesson::accept,
        onLessonReply = guidedLesson::replyFinished,
        onPronunciationReady = guidedLesson::pronunciationReady,
        onLearningUtterance = { id, session, text, spoken, assisted,guided,cues ->
            learningRepository.recordUtterance(id, session, text, spoken, assisted,guided,cues)
        },
        validateConfiguration = {
            ttsAdapter.validateSelectedCredential()
            check(apiKeyReader().isNotBlank()) {
                "尚未配置 DeepSeek API Key，请先到「供应商与底座」保存密钥"
            }
        }
    )

    val voiceCoordinator = createConversation()
    val realtimeChat = RealtimeChatController(appScope, wavRecorder, voiceCoordinator, voicePlayer,
        validate = {
            check(apiKeyReader().isNotBlank()) { "请先在设置中保存 DeepSeek API Key" }
        }, turnComplete = localVoices::isTurnComplete,
        patienceProvider = { voiceCoordinator.uiState.value.practiceSettings.turnPatience },
        createSpeechDetector = { com.eloise.app.core.audio.TenVadFactory.create(application.assets, liveConfig.value.neuralVadEnabled) })

    private val calls=java.util.concurrent.ConcurrentHashMap<String,com.eloise.app.core.call.CallReportStore>()
    private fun callsFor(id:String)=calls.getOrPut(id){com.eloise.app.core.call.CallReportStore(File(application.filesDir,"unused-calls"),id,
        companionSpaces::awaitReady,{companionSpaces.directory(id,"call_reports")})}
    val callReports get()=callsFor(companionSpaces.role.value)
    private val callBackupStores=java.util.concurrent.ConcurrentHashMap<String,com.eloise.app.core.call.CallBackupRepository>()
    val callBackups get()=companionSpaces.role.value.let{id->callBackupStores.getOrPut(id){com.eloise.app.core.call.CallBackupRepository(
        callsFor(id),application.filesDir,File(application.cacheDir,"call_backups/"+com.eloise.app.core.serialization.Hashing.sha256Hex(id)))}}
    val callRecap = com.eloise.app.core.call.CallRecapGenerator(chatAdapter) { liveConfig.value.primaryDeepSeekConnection().defaultChatModel }
    val callConversation = createConversation(phone = true)
    val callRealtime = RealtimeChatController(appScope, wavRecorder, callConversation, voicePlayer,
        validate = { check(apiKeyReader().isNotBlank()) { "请先保存 API Key" } }, turnComplete = localVoices::isTurnComplete,
        patienceProvider = { callConversation.uiState.value.practiceSettings.turnPatience },
        createSpeechDetector = { com.eloise.app.core.audio.TenVadFactory.create(application.assets, liveConfig.value.neuralVadEnabled) })
    val callRoutes = com.eloise.app.core.call.CallAudioRoutes(application) { phoneCalls.hangUp("音频被其他应用占用") }
    val phoneCalls: com.eloise.app.core.call.VoiceCallController = com.eloise.app.core.call.VoiceCallController(appScope,
        callConversation, callRealtime, wavRecorder, voicePlayer, callRoutes, callReports,
        beforeStart = { realtimeChat.stopAndJoin(); voiceCoordinator.interruptActiveTurn("phone_start"); wavRecorder.cancelRecording() },
        allowed = { guidedLesson.active.value == null && spacesReady.value && !switchingCompanion.value },
        reportsProvider={callReports})
    val callProximity = com.eloise.app.core.call.CallProximityScreen(application, appScope)
    val ttsServiceSettings=com.eloise.app.core.provider.TtsServiceSettings(settingsStore,credentialStore){
        !phoneCalls.state.value.active && !phoneCalls.state.value.ending && !wavRecorder.isRecording.value &&
            !realtimeChat.state.value.active && !voicePlayer.isBusy.value && voiceCoordinator.uiState.value.activeStatusText==null
    }
    val lessonBackups=com.eloise.app.core.learning.LessonProgressBackupRepository(application.filesDir,
        File(application.cacheDir,"lesson-progress-backups"),guidedLesson,{companionSpaces.role.value},companionName={id->
            com.eloise.app.core.character.CompanionProfile.entries.firstOrNull{it.id==id}?.displayName
                ?: liveConfig.value.customCharacters.firstOrNull{it.id==id}?.name
        }){owner,expected,incoming->
        settingsStore.withStableCompanion(owner){
            check(spacesReady.value && !switchingCompanion.value && companionSpaces.role.value==owner){"角色已变化，请重新导入"}
            check(!phoneCalls.state.value.active && !phoneCalls.state.value.ending && !wavRecorder.isRecording.value &&
                !realtimeChat.state.value.active && voiceCoordinator.uiState.value.activeStatusText==null){"请先结束当前语音"}
            guidedLesson.replacePendingFromBackup(expected,incoming)
        }
    }

    init {
        settingsStore.changeCompanion={_,next,commit->
            companionSpaces.awaitReady()
            check(!phoneCalls.state.value.active && !phoneCalls.state.value.ending && !phoneCalls.hasUnsavedReport){"请先挂断并保存通话"}
            check(guidedLesson.active.value==null && guidedLesson.pending.value==null){"请先结束或丢弃当前课程"}
            _switchingCompanion.value=true
            try { withContext(NonCancellable) {
                realtimeChat.stopAndJoin();callRealtime.stopAndJoin();wavRecorder.cancelRecording()
                callConversation.interruptActiveTurn("companion_switch")
                voiceCoordinator.switchCompanion(next,{chatSessions.loadFor(next)}){
                    commit();liveConfig.first{it.selectedCompanionId==next};companionSpaces.select(next)
                }
                callConversation.startNewConversation();callsFor(next).refresh()
            }}finally{_switchingCompanion.value=false}
        }
        appScope.launch {
            try {
            val initial=settingsStore.strictSnapshot().selectedCompanionId
            companionSpaces.initialize(initial)
            withContext(Dispatchers.IO){database.withTransaction {
                val dao=database.learningAssetDao()
                dao.getAllMemories().filter{!com.eloise.app.core.learning.CompanionMemory.tagged(it.memoryId)}.forEach{entry->
                    dao.upsertMemories(listOf(entry.copy(memoryId=com.eloise.app.core.learning.CompanionMemory.id(companionSpaces.legacyOwner,entry.memoryId))))
                    dao.deleteMemory(entry.memoryId)
                }
            }}
            voiceCoordinator.uiState.first{!it.isRestoring}
            liveConfig.first{it.selectedCompanionId==initial}
            _spacesReady.value=true
            }catch(c:kotlinx.coroutines.CancellationException){throw c}
            catch(_:Exception){_spacesIssue.value="角色资料未能读取，原文件已保留。请重新启动应用后重试。"}
        }
        appScope.launch {
            var lastActivityRevision = 0L
            val chatInput = kotlinx.coroutines.flow.combine(wavRecorder.isRecording, realtimeChat.state, realtimeChat.detection) { recording, realtime, detection ->
                recording && (!realtime.active || detection.speechDetected)
            }
            kotlinx.coroutines.flow.combine(voiceCoordinator.uiState, chatInput,
                voicePlayer.isSpeaking, phoneCalls.state) { session, recording, speaking, call ->
                val userId = session.bubbles.lastOrNull { it.role == com.eloise.app.core.provider.ChatRole.USER }?.id
                val newTurn = session.userActivityRevision > 0 && session.userActivityRevision != lastActivityRevision
                lastActivityRevision = session.userActivityRevision
                Triple(call.active && !call.connecting && !call.ending,
                    recording || (userId != null && (speaking || session.activeStatusText != null)), newTurn)
            }.collect { (call, busy, newTurn) -> studyRecorder.activity(call, busy, newTurn) }
        }
        appScope.launch { try{characters.pruneUnusedImages()}catch(c:kotlinx.coroutines.CancellationException){throw c}catch(_:Exception){ /* Never discard images when stored settings cannot be decoded. */ } }
        appScope.launch { modelPackManager.refreshInstalledStates(); callReports.refresh(); callBackups.pruneAbandonedPreviews(); chatBackups.pruneAbandonedPreviews(); historyBackups.pruneAbandonedPreviews() }
        appScope.launch { lessonBackups.pruneAbandonedPreviews() }
        appScope.launch { speechProtection.pruneAbandoned() }
        appScope.launch { wordbooks.load() }
        appScope.launch { targetSpeechExtractor.pruneAbandoned() }
        appScope.launch {
            kotlinx.coroutines.flow.combine(phoneCalls.state, callRoutes.state, liveConfig) { call, route, config ->
                Triple(call.active && !call.ending, config.proximityScreenEnabled, route.routes.firstOrNull { it.id == route.currentId }?.type)
            }.collect { (active,enabled,type) -> callProximity.update(active,enabled,type) }
        }
    }
}

class EloiseApplication : Application() {
    lateinit var container: EloiseAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = EloiseAppContainer(this)
    }
}
