package com.eloise.app.ui.chat

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import com.eloise.app.ui.theme.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.PronunciationAssessmentResult
import com.eloise.app.core.learning.WordPracticeTarget

@Composable
fun PronunciationFeedback(bubble: ConversationBubble, onPractice:((WordPracticeTarget)->Unit)?=null,onAssess: (String) -> Unit) {
    var showDetails by remember(bubble.id) { mutableStateOf(false) }
    var reference by remember(bubble.id, bubble.pronunciationReference) {
        mutableStateOf(bubble.pronunciationReference ?: bubble.text)
    }
    val result = bubble.pronunciation
    when {
        bubble.isAssessingPronunciation -> Text("正在评估发音…", style = MaterialTheme.typography.bodySmall)
        result is PronunciationAssessmentResult.Scored -> Text(
            "发音准确度 · ${result.overallAccuracy}/100", style = MaterialTheme.typography.titleSmall,color=scoreColor(result.overallAccuracy))
        result is PronunciationAssessmentResult.Unavailable -> Text(
            "暂未评分：${result.reason}", style = MaterialTheme.typography.bodySmall)
    }
    MessageActionButton(onClick = { showDetails = true }) {
        Text(if (result is PronunciationAssessmentResult.Scored) "查看逐词评分" else "发音评估 / 修改参考文本")
    }
    if (showDetails) AlertDialog(
        onDismissRequest = { showDetails = false },
        title = { Text("发音评估") },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("实验性美音评分 · 依据原始录音\n自由聊天默认按语音识别文本评估；识别有误时，请修改为你原本想说的英文再评估。",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = reference, onValueChange = { reference = it },
                    label = { Text("参考英文") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                    enabled = bubble.localUserAudioPath != null && !bubble.isAssessingPronunciation)
                if (bubble.localUserAudioPath == null) Text("原声文件不可用，保留已有评分。", style=MaterialTheme.typography.bodySmall)
                if (reference.trim() != bubble.pronunciationReference?.trim() && result != null) {
                    Text("参考文本已修改；下方为上次结果，点击重新评估后更新。", style = MaterialTheme.typography.bodySmall)
                }
                if (bubble.isAssessingPronunciation) LinearProgressIndicator(Modifier.fillMaxWidth())
                when (result) {
                    is PronunciationAssessmentResult.Scored -> {
                        Text("发音准确度 ${result.overallAccuracy}/100", style = MaterialTheme.typography.titleMedium,color=scoreColor(result.overallAccuracy))
                        Text("整句和单词分数由音素分数取平均得到。当前未评估流利度、韵律和重音。",
                            style = MaterialTheme.typography.bodySmall)
                        result.wordScores.forEachIndexed { index,word ->
                            val target=remember(result,index,bubble.localUserAudioPath){runCatching{WordPracticeTarget.from(result,index,bubble.localUserAudioPath)}.getOrNull()}
                            val phones=target?.phones.orEmpty()
                            val phoneColors=phones.map{scoreColor(it.accuracyScore)}
                            Column {
                                Text("${word.word}   ${word.accuracyScore}/100", style = MaterialTheme.typography.titleSmall,color=scoreColor(word.accuracyScore))
                                Text(androidx.compose.ui.text.buildAnnotatedString {
                                    phones.forEachIndexed { i,phone->
                                        if(i>0)append(" · ")
                                        pushStyle(androidx.compose.ui.text.SpanStyle(color=phoneColors[i],fontWeight=androidx.compose.ui.text.font.FontWeight.Medium))
                                        append("${phone.phone.removeSuffix("0")} ${phone.accuracyScore}");pop()
                                    }
                                },style=MaterialTheme.typography.bodySmall)
                                if(onPractice!=null)MessageActionButton(enabled=target!=null && !bubble.isAssessingPronunciation &&
                                    reference.trim()==(bubble.pronunciationReference ?: bubble.text).trim(),onClick={
                                        target?.let{showDetails=false;onPractice(it)}
                                    },modifier=Modifier.testTag("practice-word-$index")){Text("练这个词")}
                            }
                        }
                        Text("音素以 ARPAbet 显示。模型：${result.modelName}；基于中国学习者朗读语料训练，自由聊天中的分数仅供练习参考。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    is PronunciationAssessmentResult.Unavailable -> Text(result.reason,color=feedbackColor(FeedbackTone.CAUTION))
                    null -> Unit
                }
            }
        },
        confirmButton = {
            MessageActionButton(onClick = { onAssess(reference) },
                enabled = bubble.localUserAudioPath != null && reference.isNotBlank() && !bubble.isAssessingPronunciation) { Text("重新评估") }
        },
        dismissButton = { MessageActionButton(onClick = { showDetails = false }) { Text("关闭") } }
    )
}
