package com.eloise.app.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.core.learning.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.eloise.app.core.provider.PronunciationAssessmentResult
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassCard

@Composable
fun ChatRecapDialog(recap:ChatRecap,service:ChatRecapAdviceService,onDismiss:()->Unit) {
    val scope=rememberCoroutineScope()
    var advice by remember(recap){mutableStateOf<RecapAdvice?>(null)}
    var busy by remember(recap){mutableStateOf(false)}
    var error by remember(recap){mutableStateOf<String?>(null)}
    val lifecycle=LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)onDismiss()}
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer)}
    }
    AlertDialog(onDismissRequest=onDismiss,modifier=Modifier.navigationBarsPadding().testTag("chat-recap"),title={Text("本次聊天回顾")},text={
        LazyColumn(Modifier.heightIn(max=400.dp).testTag("recap-list"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item {
                if(recap.recent.isNotEmpty())TextButton(enabled=!busy,onClick={scope.launch{
                    busy=true;error=null;advice=null
                    try{advice=service.fetch(RecapAdviceTarget.capture(recap))}
                    catch(c:CancellationException){throw c}
                    catch(_:RecapAdviceTimeout){error="回顾请求超时，请重试"}
                    catch(_:Exception){error="暂时无法生成回顾，请重试或检查连接设置"}
                    finally{busy=false}
                }},modifier=Modifier.testTag("recap-generate")){Text(if(busy)"正在生成…" else if(error!=null)"重试 AI 回顾" else if(advice!=null)"重新生成 AI 回顾" else "生成 AI 回顾")}
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let{Text(it,Modifier.testTag("recap-error"),color=MaterialTheme.colorScheme.error)}
                advice?.let{result->Column(verticalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.testTag("recap-advice")){
                    Text(result.summaryZh)
                    Text("原话：${result.quote}")
                    Text(result.tipZh)
                    Text(result.practiceEn)
                    Text("AI 建议 · 仅参考最近 ${recap.recent.size} 条发言的文字片段",style=MaterialTheme.typography.labelSmall)
                }}
            }
            item {Text("你的发言 ${recap.userTurns} · 完整回复 ${recap.assistantReplies}",Modifier.testTag("recap-count"))}
            item {Text(if(recap.userTurns==0)"还没有你的发言。" else "最近 ${recap.recent.size} 条发言",style=MaterialTheme.typography.titleSmall)}
            itemsIndexed(recap.recent,key={_,turn->turn.id}){index,turn->
                GlassCard(Modifier.fillMaxWidth()) {Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text("${recap.userTurns-recap.recent.size+index+1}",style=MaterialTheme.typography.labelSmall)
                    Text(turn.text,Modifier.testTag("recap-turn-${turn.id}"))
                    if(turn.assistedRead)Text("辅助朗读",style=MaterialTheme.typography.labelSmall)
                    (turn.pronunciation as? PronunciationAssessmentResult.Scored)?.let{score->
                        Text("已有发音准确度 ${score.overallAccuracy} / 100")
                        turn.pronunciationReference?.takeIf{it!=turn.text}?.let{Text("评分参考：$it")}
                        Text("实验性美音参考分，未评估流利度和韵律。",style=MaterialTheme.typography.bodySmall)
                    }
                }}
            }
            item {Text("仅整理本次记录，不生成总分或掌握判断。更早发言和逐词详情可在聊天中查看。",style=MaterialTheme.typography.bodySmall)}
        }
    },confirmButton={TextButton(onClick=onDismiss,modifier=Modifier.testTag("recap-close")){Text("关闭")}})
}
