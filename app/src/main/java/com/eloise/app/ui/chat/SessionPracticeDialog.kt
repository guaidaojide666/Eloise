package com.eloise.app.ui.chat

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.audio.TurnPatience
import kotlin.math.roundToInt

@Composable
fun SessionPracticeDialog(current:SessionPracticeSettings,onDismiss:()->Unit,onApply:(SessionPracticeSettings)->Unit) {
    var initiative by rememberSaveable{mutableIntStateOf(current.initiative)}
    var listening by rememberSaveable{mutableStateOf(current.listeningMode)}
    var streaming by rememberSaveable{mutableStateOf(current.streamReplies)}
    var confirmVoice by rememberSaveable{mutableStateOf(current.confirmVoiceBeforeSend)}
    var patience by rememberSaveable{mutableStateOf(current.turnPatience)}
    val height=(LocalConfiguration.current.screenHeightDp.dp*.5f).coerceAtMost(360.dp)
    AlertDialog(modifier=Modifier.navigationBarsPadding(),onDismissRequest=onDismiss,title={Text("会话设置")},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("聊天主动性：${if(initiative>0)"+" else ""}$initiative",style=MaterialTheme.typography.titleSmall)
        Slider(value=initiative.toFloat(),onValueChange={initiative=it.roundToInt()},valueRange=-5f..5f,steps=9)
        Text(when{
            initiative<=-3->"更愿意倾听和回应，也会分享感受，很少主动另找话题。"
            initiative<0->"以你的话题为主，偶尔接话或分享联想。"
            initiative==0->"自然平衡：回应你，也适时接着聊。"
            initiative<3->"稍主动：话题快结束时，温和地带出相关内容。"
            else->"很健谈：善于抓住话尾，主动引出下一个相关话题。"
        })
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("听力模式（先听再看字幕）",Modifier.weight(1f));Switch(listening,{listening=it})}
        Text("回复方式",style=MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Row(Modifier.weight(1f).selectable(selected=streaming,role=Role.RadioButton,onClick={streaming=true}).testTag("reply-streaming"),verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=streaming,onClick=null);Text("流式")}
            Row(Modifier.weight(1f).selectable(selected=!streaming,role=Role.RadioButton,onClick={streaming=false}).testTag("reply-complete"),verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=!streaming,onClick=null);Text("非流式")}
        }
        Text(if(streaming)"边生成边显示和朗读" else "等待完整回复后显示和朗读",style=MaterialTheme.typography.bodySmall)
        TurnPatienceSelector(patience){patience=it}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
            Text("语音发送前确认",Modifier.weight(1f));Switch(confirmVoice,{confirmVoice=it},modifier=Modifier.testTag("confirm-voice-setting"))}
        Text("识别后可修改文字再发送，保留原声；仅自由聊天。",style=MaterialTheme.typography.bodySmall)
    }},confirmButton={TextButton(onClick={onApply(current.copy(initiative=initiative,listeningMode=listening,streamReplies=streaming,turnPatience=patience,confirmVoiceBeforeSend=confirmVoice))}){Text("应用到本会话")}},
        dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
}

@Composable
fun TurnPatienceSelector(value:TurnPatience,onChange:(TurnPatience)->Unit) {
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("等待耐心",style=MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth()) {
            TurnPatience.entries.forEach { choice ->
                Row(Modifier.weight(1f).heightIn(min=48.dp)
                    .selectable(selected=value==choice,role=Role.RadioButton,onClick={onChange(choice)})
                    .testTag("patience-${choice.name.lowercase()}"),verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(selected=value==choice,onClick=null);Text(choice.label)
                }
            }
        }
        Text(when(value){
            TurnPatience.QUICK->"更快接话，适合流畅表达。"
            TurnPatience.NATURAL->"自然等待，适合日常交流。"
            TurnPatience.PATIENT->"多等一会儿，适合想词和长停顿。"
        }+"下一段自动收音生效。",style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun TurnPatienceDialog(current:TurnPatience,onDismiss:()->Unit,onApply:(TurnPatience)->Unit) {
    var patience by rememberSaveable{mutableStateOf(current)}
    AlertDialog(modifier=Modifier.navigationBarsPadding(),onDismissRequest=onDismiss,title={Text("通话设置")},
        text={TurnPatienceSelector(patience){patience=it}},
        confirmButton={TextButton(onClick={onApply(patience)}){Text("应用")}},
        dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
}
