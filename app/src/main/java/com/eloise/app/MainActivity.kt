package com.eloise.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eloise.app.ui.call.VoiceCallScreen
import com.eloise.app.ui.learning.*
import com.eloise.app.ui.chat.FreeChatScreen
import com.eloise.app.ui.settings.SettingsFoundationScreen
import com.eloise.app.ui.theme.*
import com.eloise.app.ui.scene.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onStop() {
        super.onStop()
        val container=(application as EloiseApplication).container
        container.appScope.launch{container.guidedLesson.flushCheckpoint()}
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(android.os.Build.VERSION.SDK_INT>=29) window.isNavigationBarContrastEnforced = false
        val appContainer = (application as EloiseApplication).container
        setContent {
            EloiseTheme {
                val ready by appContainer.spacesReady.collectAsState()
                val spacesIssue by appContainer.spacesIssue.collectAsState()
                val switching by appContainer.switchingCompanion.collectAsState()
                val companion by appContainer.companionSpaces.role.collectAsState()
                if(!ready) { Box(Modifier.fillMaxSize().padding(24.dp),contentAlignment=Alignment.Center){Text(spacesIssue ?: "正在读取角色…")};return@EloiseTheme }
                key(companion) {
                var currentTab by rememberSaveable { mutableIntStateOf(0) }
                var calibrationOpen by rememberSaveable { mutableStateOf(false) }
                var backgroundVoiceOpen by rememberSaveable { mutableStateOf(false) }
                var phoneOpen by rememberSaveable { mutableStateOf(false) }
                var chatImmersive by rememberSaveable { mutableStateOf(false) }
                val lesson by appContainer.guidedLesson.active.collectAsState()
                val config by appContainer.liveConfig.collectAsState()
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
                val overlay = calibrationOpen || backgroundVoiceOpen || phoneOpen
                val immersive = chatImmersive && currentTab == 0 && lesson == null && !overlay
                val chatVisible = currentTab == 0 && lesson == null && !overlay && !immersive
                DisposableEffect(lifecycleState, chatVisible) {
                    appContainer.studyRecorder.visibility(lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED), chatVisible)
                    onDispose { appContainer.studyRecorder.visibility(false, false) }
                }
                BackHandler(immersive) { chatImmersive = false }
                DisposableEffect(immersive) {
                    val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    val previousBehavior = controller.systemBarsBehavior
                    if(immersive) {
                        controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                    }
                    onDispose {
                        if(immersive) {
                            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                            controller.systemBarsBehavior = previousBehavior
                        }
                    }
                }
                val haze = rememberHazeState()
                CompositionLocalProvider(LocalGlassSource provides haze, LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
                    val density = LocalDensity.current
                    val navigationHeight = 66.dp + (16 * (density.fontScale - 1f).coerceAtLeast(0f)).dp
                    val navigationSide = if(maxWidth < 360.dp) 12.dp else 20.dp
                    val systemBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
                    SceneBackdrop(config.photoBackgroundEnabled,Modifier.fillMaxSize().hazeSource(haze),profile=config.selectedCompanion())
                    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
                    val bottomInset = if(overlay || keyboardVisible || immersive) 0.dp else navigationHeight + 16.dp + systemBottom
                    Box(Modifier.fillMaxSize()) {
                    // Retain connection drafts, but do not place or expose the covered page.
                    Box(Modifier.fillMaxSize().then(if(calibrationOpen || backgroundVoiceOpen || phoneOpen)Modifier.clearAndSetSemantics{} else Modifier).layout { measurable,constraints->
                        val page=measurable.measure(constraints)
                        layout(page.width,page.height){if(!calibrationOpen && !backgroundVoiceOpen && !phoneOpen)page.placeRelative(0,0)}
                    }) {
                    when (currentTab) {
                        0 -> if(lesson!=null)LessonChatGate(appContainer,Modifier.padding(bottom=bottomInset)){currentTab=3}
                        else FreeChatScreen(
                            container = appContainer,
                            modifier = Modifier.padding(bottom = bottomInset),
                            immersive = immersive,
                            onToggleImmersive = { chatImmersive = !chatImmersive },
                            onCalibrate = {calibrationOpen=true},
                            onBackgroundVoice = {backgroundVoiceOpen=true}
                        )
                        1 -> LearningScreen(appContainer,Modifier.padding(bottom=bottomInset))
                        3 -> LessonScreen(appContainer,Modifier.padding(bottom=bottomInset))
                        else -> SettingsFoundationScreen(
                            container = appContainer,
                            modifier = Modifier.padding(bottom = bottomInset),
                            onCalibrate = {calibrationOpen=true},
                            onBackgroundVoice = {backgroundVoiceOpen=true}
                        )
                    }
                    }
                    if(!overlay && !keyboardVisible && !immersive) {
                        GlassPanel(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal=navigationSide,vertical=8.dp)
                            .widthIn(max=460.dp).fillMaxWidth().height(navigationHeight).testTag("glass-navigation"),radius=34) {
                            BoxWithConstraints(Modifier.fillMaxSize().padding(5.dp)) {
                            val labelStyle = MaterialTheme.typography.labelMedium
                            val fullChatLabelWidth = rememberTextMeasurer().measure(AnnotatedString("自由聊天"),labelStyle).size.width
                            val compactChatLabel = fullChatLabelWidth > with(density) { (maxWidth / 5 - 4.dp).toPx() }
                            Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
                                val items = listOf("自由聊天" to Icons.Outlined.ChatBubbleOutline,"课程" to Icons.AutoMirrored.Outlined.MenuBook,
                                    "通话" to Icons.Outlined.Call,"学习" to Icons.Outlined.School,"设置" to Icons.Outlined.Settings)
                                items.forEachIndexed { index,(label,icon) ->
                                    val tab = listOf(0,3,-1,1,2)[index]
                                    val selected = currentTab==tab
                                    Column(Modifier.weight(1f).fillMaxHeight().background(
                                        if(selected) MaterialTheme.colorScheme.surface.copy(alpha=.52f) else Color.Transparent,CircleShape)
                                        .testTag(if(index==2) "open-phone" else "navigation-tab-$index")
                                        .semantics { role=Role.Tab; this.selected=selected; contentDescription=label }
                                        .clickable { if(index==2)phoneOpen=true else currentTab=tab },
                                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                        Icon(icon,contentDescription=null,modifier=Modifier.size(21.dp),tint=MaterialTheme.colorScheme.onSurface)
                                        Text(if(index==0 && compactChatLabel) "聊天" else label,
                                            modifier=Modifier.fillMaxWidth().testTag("navigation-label-$index"),
                                            textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                                            maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis,
                                            style=labelStyle,color=MaterialTheme.colorScheme.onSurface)
                                    }
                                }
                            }
                            }
                        }
                    }
                    if(calibrationOpen)LevelCalibrationScreen(appContainer){calibrationOpen=false}
                    if(backgroundVoiceOpen)BackgroundVoiceScreen(appContainer){backgroundVoiceOpen=false}
                    if(phoneOpen)VoiceCallScreen(appContainer){phoneOpen=false}
                    if(switching)Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface.copy(alpha=.90f))
                        .clickable{ },contentAlignment=Alignment.Center){Text("正在切换角色…")}
                    }
                }
                }
                }
            }
        }
    }
}
