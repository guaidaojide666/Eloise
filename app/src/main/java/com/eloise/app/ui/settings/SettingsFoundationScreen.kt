package com.eloise.app.ui.settings

import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassButton as OutlinedButton
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.provider.ApiKeyMasker
import com.eloise.app.core.provider.CapabilityProbeResult
import com.eloise.app.core.provider.DraftVerificationReport
import com.eloise.app.core.provider.ModelPackCatalog
import com.eloise.app.core.provider.ModelPackState
import com.eloise.app.core.provider.ProviderConnection
import com.eloise.app.core.provider.ProviderConnectionDraft
import com.eloise.app.core.provider.ProviderType
import com.eloise.app.core.storage.AppConfigurationState
import kotlinx.coroutines.launch
import com.eloise.app.core.learning.EnglishPracticeLevel
import com.eloise.app.ui.learning.MemoryManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsFoundationScreen(
    container: EloiseAppContainer,
    modifier: Modifier = Modifier,
    onCalibrate:(()->Unit)?=null,
    onBackgroundVoice:(()->Unit)?=null
) {
    val scope = rememberCoroutineScope()
    val savedConfig by container.settingsStore.state.collectAsState(initial = AppConfigurationState())
    val packStates by container.modelPackManager.states.collectAsState()
    var useModelMirror by rememberSaveable { mutableStateOf(false) }

    val primaryConnection = savedConfig.primaryDeepSeekConnection()

    var baseUrlInput by remember(primaryConnection.baseUrl) {
        mutableStateOf(primaryConnection.baseUrl)
    }
    var chatModelInput by remember(primaryConnection.defaultChatModel) {
        mutableStateOf(primaryConnection.defaultChatModel)
    }
    var selectedVoice by remember(primaryConnection.defaultVoiceId) {
        mutableStateOf(primaryConnection.defaultVoiceId)
    }
    var apiKeyDraft by remember { mutableStateOf("") }
    var savedMaskedKey by remember { mutableStateOf("加载中...") }

    var isProbing by remember { mutableStateOf(false) }
    var probeReport by remember { mutableStateOf<DraftVerificationReport?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var showMemory by remember { mutableStateOf(false) }
    if(showMemory)MemoryManager(container){showMemory=false}

    LaunchedEffect(primaryConnection.credentialAlias) {
        val secret = container.credentialStore.getSecret(primaryConnection.credentialAlias)
        savedMaskedKey = ApiKeyMasker.mask(secret)
        container.modelPackManager.refreshInstalledStates()
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor=Color.Transparent),
                title = { Text("设置") }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            if(onBackgroundVoice!=null)OutlinedButton(onClick=onBackgroundVoice,modifier=Modifier.fillMaxWidth().testTag("settings-background-voice")){Text("角色")}

            UserProfileSettings(container)

            TtsServiceSettingsCard(container)

            SpeechProtectionSettings(container)

            Card {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("收音与通话",style=MaterialTheme.typography.titleMedium)
                    Text("聊天语速",style=MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        listOf(.85f,.9f,1f).forEach{speed->
                            FilterChip(selected=kotlin.math.abs(savedConfig.conversationSpeechSpeed()-speed)<.001f,
                                onClick={scope.launch{container.settingsStore.update{it.copy(defaultSpeechSpeed=speed)}}},
                                label={Text(if(speed==1f)"1.0×" else if(speed==.9f)"0.9×" else "0.85×")},
                                modifier=Modifier.testTag("conversation-speed-$speed"))
                        }
                    }
                    Text("聊天语音识别",style=MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        com.eloise.app.core.provider.ConversationAsrMode.entries.forEach{mode->
                            FilterChip(selected=savedConfig.conversationAsrMode==mode,onClick={scope.launch{container.settingsStore.update{it.copy(conversationAsrMode=mode)}}},
                                label={Text(mode.label)},modifier=Modifier.testTag("conversation-asr-${mode.name}"))
                        }
                    }
                    Text(if(savedConfig.conversationAsrMode==com.eloise.app.core.provider.ConversationAsrMode.CLOUD)"聊天录音上传至已配置的 DeepSeek 服务。" else "使用已下载的离线识别包；缺包时提示，不转云端。",style=MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("本地人声检测",Modifier.weight(1f))
                        Switch(savedConfig.neuralVadEnabled,{enabled->scope.launch{container.settingsStore.update{it.copy(neuralVadEnabled=enabled)}}},Modifier.testTag("neural-vad-enabled"))
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("听筒贴耳熄屏",Modifier.weight(1f))
                        Switch(savedConfig.proximityScreenEnabled,{enabled->scope.launch{container.settingsStore.update{it.copy(proximityScreenEnabled=enabled)}}},Modifier.testTag("proximity-screen-enabled"))
                    }
                }
            }

            Card {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("口语水平（A1–C2）",style=MaterialTheme.typography.titleMedium)
                    Text("控制对话、句式和课程表达难度；与四级、六级、雅思等词书分别设置。",style=MaterialTheme.typography.bodySmall)
                    if(onCalibrate!=null)OutlinedButton(onClick=onCalibrate,modifier=Modifier.testTag("open-calibration")){Text("两步选择练习难度")}
                    EnglishPracticeLevel.labels.chunked(3).forEachIndexed { row,labels ->
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            labels.forEachIndexed { column,label ->
                                val number=row*3+column+1
                                FilterChip(selected=savedConfig.spokenLevel==number,onClick={
                                    scope.launch{container.settingsStore.setPracticeLevel(number)}
                                },label={Text(label)})
                            }
                        }
                    }
                }
            }

            Card {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("长期记忆",style=MaterialTheme.typography.titleMedium)
                    Text("管理你确认的事实、偏好推测和往期纪要。${if(savedConfig.memoryEnabled)"后续自由聊天会参考已保存内容。" else "已关闭聊天中的长期记忆。"}",style=MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick={container.realtimeChat.stop();showMemory=true}){Text("管理长期记忆")}
                }
            }

            Card {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("自然带入到期词汇",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                        Switch(savedConfig.wordSteeringEnabled,onCheckedChange={enabled->
                            scope.launch{container.settingsStore.update{it.copy(wordSteeringEnabled=enabled)}}
                        },modifier=Modifier.testTag("word-steering-enabled"))
                    }
                }
            }

            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "DeepSeek",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "已保存密钥：$savedMaskedKey",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = baseUrlInput,
                        onValueChange = { baseUrlInput = it },
                        label = { Text("Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = { apiKeyDraft = it },
                        label = { Text("API Key（留空保留原密钥）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = chatModelInput,
                        onValueChange = { chatModelInput = it },
                        label = { Text("对话模型") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            enabled = !isProbing,
                            onClick = {
                                scope.launch {
                                    isProbing = true
                                    statusBanner = null
                                    val effectiveKey = apiKeyDraft.trim().ifEmpty {
                                        container.credentialStore.getSecret(primaryConnection.credentialAlias).orEmpty()
                                    }
                                    val draft = ProviderConnectionDraft(
                                        providerType = ProviderType.DEEPSEEK,
                                        rawBaseUrl = baseUrlInput,
                                        rawApiKey = effectiveKey,
                                        chatModel = chatModelInput,
                                        voiceId = selectedVoice
                                    )
                                    probeReport = container.verifyConversationDraft(draft)
                                    isProbing = false
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isProbing) "探测中..." else "测试表单草稿连通性")
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    if (apiKeyDraft.isNotBlank()) {
                                        container.credentialStore.putSecret(
                                            ProviderConnection.DEFAULT_DEEPSEEK_CREDENTIAL_ALIAS,
                                            apiKeyDraft
                                        )
                                        savedMaskedKey = ApiKeyMasker.mask(apiKeyDraft)
                                        apiKeyDraft = ""
                                    }
                                    container.settingsStore.update { current ->
                                        val updatedConn = current.primaryDeepSeekConnection().copy(
                                            baseUrl = baseUrlInput,
                                            defaultChatModel = chatModelInput.trim().ifEmpty { "deepseek-chat" },
                                            defaultVoiceId = selectedVoice
                                        )
                                        current.copy(connections = listOf(updatedConn))
                                    }
                                    statusBanner = "已保存连接配置与加密凭据"
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("保存配置")
                        }
                    }

                    if (isProbing) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                    }

                    probeReport?.let { report ->
                        HorizontalDivider()
                        Text(
                            text = "草稿实测结果 (规范化地址: ${report.normalizedBaseUrl})",
                            style = MaterialTheme.typography.labelLarge
                        )
                        ProbeRow(report.chat)
                        ProbeRow(report.asr)
                        ProbeRow(report.tts)
                    }

                    statusBanner?.let { msg ->
                        Text(
                            text = msg,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "离线模型",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text("自由聊天使用已配置的 DeepSeek 服务，可直接使用。",
                        style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("使用 hf-mirror.com 下载线路", modifier = Modifier.weight(1f))
                        Switch(checked = useModelMirror, onCheckedChange = { useModelMirror = it })
                    }
                    Text("安装后会自动用于聊天。文件较大，建议连接 Wi-Fi。", style = MaterialTheme.typography.bodySmall)
                    ModelPackCatalog.allBuiltInSpecs.filter{it.id !in listOf(ModelPackCatalog.KOKORO_MULTIVOICE_TTS.id,ModelPackCatalog.OWNER_VOICE.id,ModelPackCatalog.TARGET_SPEECH.id)}.forEach { spec ->
                        val packState = packStates[spec.id] ?: if (spec.artifacts.isEmpty()) {
                            ModelPackState.Unavailable
                        } else {
                            ModelPackState.NotInstalled
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = spec.title,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = spec.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            ModelPackDownloadControls(spec,packState,onDownload={
                                container.appScope.launch {
                                    val selected=if(useModelMirror)spec.copy(artifacts=spec.artifacts.map{artifact->
                                        artifact.copy(downloadUrl=artifact.downloadUrl.replace("https://huggingface.co/","https://hf-mirror.com/"))
                                    })else spec
                                    container.modelPackManager.downloadAndInstall(selected)
                                }
                            },onPause={container.modelPackManager.pauseDownload(spec.id)})
                            HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ProbeRow(result: CapabilityProbeResult) {
    val badge = if (result.passed) "[PASS]" else "[FAIL]"
    Text(
        text = "$badge ${result.capabilityName}: ${result.message}",
        style = MaterialTheme.typography.bodySmall,
        color = if (result.passed) {
            MaterialTheme.colorScheme.secondary
        } else {
            MaterialTheme.colorScheme.error
        }
    )
}
