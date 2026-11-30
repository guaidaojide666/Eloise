package com.eloise.app.ui.learning

import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassCard as ElevatedCard
import com.eloise.app.ui.theme.GlassCard as OutlinedCard
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassButton as OutlinedButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.core.storage.*
import com.eloise.app.ui.chat.FreeChatScreen
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LessonScreen(container:EloiseAppContainer,modifier:Modifier=Modifier,initialPlan:LessonPlan?=null,onExit:(()->Unit)?=null) {
    val controller=container.guidedLesson
    val active by controller.active.collectAsState()
    val pending by controller.pending.collectAsState()
    val checkpointReady by controller.checkpointReady.collectAsState()
    val checkpointIssue by controller.checkpointIssue.collectAsState()
    val call by container.phoneCalls.state.collectAsState()
    val reports by remember(container){container.database.lessonReportDao().observeAll()}.collectAsState(initial=emptyList())
    val words by container.learningRepository.words.collectAsState(initial=emptyList())
    val config by container.liveConfig.collectAsState()
    val bookState by container.wordbooks.state.collectAsState()
    val bookEntries=remember(bookState,words){container.wordbooks.selected(words)}
    val session by container.voiceCoordinator.uiState.collectAsState()
    val recording by container.wavRecorder.isRecording.collectAsState()
    val playback by container.voicePlayer.isBusy.collectAsState()
    val realtime by container.realtimeChat.state.collectAsState()
    val backup=rememberLessonProgressActions(container.lessonBackups,controller,
        enabled=checkpointReady && checkpointIssue==null && !call.active && !call.ending && !recording && !playback && !realtime.active &&
            session.activeStatusText==null && session.bubbles.none{it.isStreaming || it.isAssessingPronunciation},
        canExport=pending!=null || active?.phase in listOf(LessonPhase.ACTIVE,LessonPhase.FINAL_REPLY,LessonPhase.SAVE_FAILED),canImport=active==null)
    val scope=rememberCoroutineScope()
    var selected by rememberSaveable(stateSaver=Saver<LessonPlan?,String>(
        save={it?.let{plan->EloiseJson.instance.encodeToString(LessonPlan.serializer(),plan)}},
        restore={runCatching{EloiseJson.instance.decodeFromString(LessonPlan.serializer(),it).validated()}.getOrNull()}
    )){mutableStateOf(initialPlan)}
    val catalog=remember(config.spokenLevel){LessonCatalog.plans(config.spokenLevel)}
    var topic by rememberSaveable{mutableStateOf("all")}
    val shownCatalog=if(topic=="all")catalog else catalog.filter{it.id.startsWith("${topic}_")}
    var history by remember{mutableStateOf<LessonReport?>(null)}
    var custom by remember{mutableStateOf(false)}
    var confirmStart by remember{mutableStateOf(false)}
    var confirmEnd by remember{mutableStateOf(false)}
    var tasks by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    var discard by remember{mutableStateOf(false)}
    fun perform(block:suspend()->Unit) {scope.launch{busy=true;notice=null
        try{block()}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "操作失败，请重试"}finally{busy=false}}}
    fun listen(text:String)=perform {
        val connection=container.liveConfig.value.primaryDeepSeekConnection()
        val wav=container.ttsAdapter.synthesizeCachedWav(text,container.liveConfig.value.selectedCompanion().voiceId)
        container.voiceCoordinator.replayUserRecording(wav.path)
    }
    val lesson=active
    when {
        !checkpointReady -> Text("正在读取课程进度…",modifier.padding(24.dp))
        lesson==null && (pending!=null || checkpointIssue!=null) -> Column(modifier.fillMaxSize().statusBarsPadding().padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("待继续课程",style=MaterialTheme.typography.titleLarge);LessonProgressMenu(backup)}
            pending?.let{saved->
                Text(saved.plan.title);Text("${EnglishPracticeLevel.cefr(saved.plan.level)} · ${saved.turns.size} / 15 轮")
                Button(enabled=!busy && !call.active && !call.ending,onClick={perform{
                    container.realtimeChat.stopAndJoin();container.voiceCoordinator.interruptActiveTurn("lesson_resume")
                    controller.resume{restored->
                        val bubbles=restored.turns.flatMap{turn->listOfNotNull(
                            com.eloise.app.core.pipeline.ConversationBubble(turn.id,com.eloise.app.core.provider.ChatRole.USER,turn.text,
                                localUserAudioPath=controller.recording(turn.audioRelativePath)?.path,
                                audioUnavailable=turn.audioRelativePath!=null && controller.recording(turn.audioRelativePath)==null,
                                pronunciation=turn.pronunciation,pronunciationReference=turn.pronunciationReference,assistedRead=turn.assisted),
                            turn.reply.takeIf{it.isNotBlank()}?.let{com.eloise.app.core.pipeline.ConversationBubble("reply_${turn.id}",com.eloise.app.core.provider.ChatRole.ASSISTANT,it,replyInterrupted=turn.replyIssue!=null)})}
                        container.voiceCoordinator.startNewConversation(lessonSession=true,resumedLesson=SavedChatSession(sessionId=restored.sessionId,bubbles=bubbles))
                    }
                }},modifier=Modifier.testTag("lesson-resume")){Text("继续课程")}
            }
            checkpointIssue?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            notice?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            TextButton(enabled=!busy,onClick={discard=true}){Text("丢弃课程进度")}
        }
        lesson!=null && lesson.phase in setOf(LessonPhase.ACTIVE,LessonPhase.FINAL_REPLY) -> {
            FreeChatScreen(container,modifier,title=lesson.plan.title,lessonMode=true,
                additionalMenuItems={dismiss->LessonProgressMenuItems(backup,dismiss)},
                inputEnabled=lesson.phase==LessonPhase.ACTIVE,highlights=controller::highlights,header={
                    checkpointIssue?.let{Text(it,color=MaterialTheme.colorScheme.error)
                        TextButton(onClick={scope.launch{controller.flushCheckpoint()}}){Text("重试保存进度")}}
                    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                        TextButton(onClick={tasks=true}){Text("${lesson.turns.size} / 15 轮 · 任务与目标词")}
                        TextButton(onClick={confirmEnd=true}){Text("结束并结算")}
                    }
                })
        }
        lesson?.report!=null -> LessonReportView(lesson.report,container,modifier,
            status=when(lesson.phase){LessonPhase.SAVING->"正在保存结算…";LessonPhase.SAVE_FAILED->lesson.error ?: "保存失败";else->"结算已保存"},
            onBack=if(lesson.phase==LessonPhase.FINISHED)({perform{
                check(container.voiceCoordinator.startNewConversation()){"新聊天未能保存，请处理后重试"}
                controller.closeIfSaved()
                onExit?.invoke()
            }}) else null,
            retry=if(lesson.phase==LessonPhase.SAVE_FAILED)({controller.finish()}) else null,onListen=::listen,notice=notice,busy=busy)
        history!=null -> LessonReportView(checkNotNull(history),container,modifier,onBack={history=null},onListen=::listen,notice=notice,busy=busy)
        else -> Column(modifier.fillMaxSize()) {
            TopAppBar(title={Text(if(selected==null) "引导课程" else "课前预热")},actions={LessonProgressMenu(backup)},navigationIcon={
                if(selected!=null)TextButton(onClick={selected=null;onExit?.invoke()}){Text("返回")}
            })
            notice?.let{Text(it,Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error)}
            checkpointIssue?.let{Text(it,Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error)
                TextButton(onClick={scope.launch{controller.flushCheckpoint()}}){Text("重试保存进度")}}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            val plan=selected
            if(plan==null)Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                (listOf("all" to "全部")+LessonTopic.entries.map{it.id to it.label}+ExpandedLessonMaterials.topics).forEach{(id,label)->
                    FilterChip(selected=topic==id,onClick={topic=id},label={Text(label)},modifier=Modifier.testTag("lesson-topic-$id"))
                }
            }
            if(plan==null) LazyColumn(modifier=Modifier.testTag("lesson-catalog"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {
                    Text("口语难度 ${EnglishPracticeLevel.cefr(config.spokenLevel)} · 共 ${catalog.size} 节",modifier=Modifier.testTag("course-count"))
                    Text("词书：${container.wordbooks.selectedName()} · 与口语等级独立",style=MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled=!busy && bookState.ready && bookEntries.size>=5,onClick={custom=true},modifier=Modifier.fillMaxWidth().testTag("lesson-from-wordbook")){Text("从当前词书生成课程")}
                }
                items(shownCatalog,key={it.id}){entry->
                    ElevatedCard(onClick={selected=entry},modifier=Modifier.fillMaxWidth().testTag("lesson-plan-${entry.id}")){
                        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Text(entry.title,style=MaterialTheme.typography.titleLarge)
                            Text(entry.words.joinToString(" · "){it.word},style=MaterialTheme.typography.bodyMedium)
                            Text("${EnglishPracticeLevel.cefr(entry.level)} · ${entry.goals.size} 个小目标",style=MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                item{if(bookEntries.size<5)Text("在学习页的词书中选一本，或添加至少 5 个词后生成课程。",style=MaterialTheme.typography.bodySmall)}
                item{Text("课程记录",style=MaterialTheme.typography.titleLarge)}
                if(reports.isEmpty())item{Text("完成或提前结束课程后，结算会保存在这里。")}
                items(reports,key={it.reportId}){entry->OutlinedCard(onClick={
                    runCatching{entry.report()}.onSuccess{history=it}.onFailure{notice="这份课程记录无法读取"}
                },modifier=Modifier.fillMaxWidth()) {Column(Modifier.padding(16.dp)) {
                    Text(entry.title);Text(lessonDate(entry.finishedAtEpochMs),style=MaterialTheme.typography.bodySmall)
                }}}
            } else LazyColumn(modifier=Modifier.testTag("lesson-warmup"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item{Text(plan.title,style=MaterialTheme.typography.headlineSmall)
                    Text("场景：${plan.scene}\nEloise：${plan.aiRole}\n你：${plan.learnerRole}")
                    Text("${EnglishPracticeLevel.cefr(plan.level)} · 最多 15 次发言；文字也占一轮。任务完成情况由你自评。",style=MaterialTheme.typography.bodySmall)
                    plan.goals.forEachIndexed{i,goal->Text("${i+1}. $goal")}}
                items(plan.words,key={it.word}){word->Card(Modifier.fillMaxWidth().testTag("lesson-word-${word.word}")) {Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text("${word.word} · ${word.partOfSpeech}",style=MaterialTheme.typography.titleLarge)
                    Text(word.meaning);Text(word.example)
                    Row{TextButton(enabled=!busy,onClick={listen(word.example)}){Text("听例句")}
                        TextButton(enabled=!busy,onClick={perform{
                            if(words.none{it.wordLower==word.word})container.learningRepository.saveWord(word.word,word.meaning,word.example,"lesson_warmup")
                            notice="${word.word} 已在单词本中"
                        }}){Text(if(words.any{it.wordLower==word.word})"已收藏" else "收藏单词")}}
                }}}
                item{Button(enabled=!busy,onClick={confirmStart=true},modifier=Modifier.fillMaxWidth().testTag("lesson-start")){Text("开始角色对话")}
                    Text("课前播放和收藏仅记为见过/听过；开口使用会另行记录。",style=MaterialTheme.typography.bodySmall)}
            }
        }
    }
    if(confirmStart)AlertDialog(onDismissRequest={confirmStart=false},title={Text("进入课程？")},
        text={Text("聊天历史会保留，课程进度自动保存在本机。重启后可在课程页继续。")},
        confirmButton={TextButton(enabled=!busy,onClick={confirmStart=false;perform{
            val plan=checkNotNull(selected)
            container.realtimeChat.stop();check(container.voiceCoordinator.startNewConversation(
                "Let's practice: ${plan.scene}. I'll be ${plan.aiRole}. You'll be ${plan.learnerRole}. You can begin when you're ready.", lessonSession=true)){"当前聊天未能保存，请处理后重试"}
            controller.begin(plan,container.voiceCoordinator.uiState.value.sessionId);selected=null
        }}){Text("进入课程")}},dismissButton={TextButton(onClick={confirmStart=false}){Text("取消")}})
    if(confirmEnd)AlertDialog(onDismissRequest={confirmEnd=false},title={Text("提前结束本课？")},
        text={Text("当前发言和自评将保存为课程结算。正在生成的回复会被打断。")},
        confirmButton={TextButton(onClick={confirmEnd=false;scope.launch{
            container.voiceCoordinator.interruptActiveTurn("lesson_ended");controller.finish()
        }}){Text("确认结算")}},dismissButton={TextButton(onClick={confirmEnd=false}){Text("继续练习")}})
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("丢弃课程进度？")},text={Text("将删除本机未结算进度，已有学习记录和课程结算保留。")},
        confirmButton={TextButton(onClick={discard=false;perform{controller.discardCheckpoint()}}){Text("确认丢弃")}},dismissButton={TextButton(onClick={discard=false}){Text("取消")}})
    if(tasks && lesson!=null)AlertDialog(onDismissRequest={tasks=false},title={Text("任务与目标词")},text={
        Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState())){
            Text("Eloise：${lesson.plan.aiRole}\n你：${lesson.plan.learnerRole}\n${lesson.plan.scene}")
            Text("目标完成情况 · 自评",style=MaterialTheme.typography.titleMedium)
            lesson.plan.goals.forEachIndexed{i,goal->Row{Checkbox(i in lesson.checkedGoals,onCheckedChange={controller.toggleGoal(i)});Text(goal,Modifier.padding(top=12.dp))}}
            Text("目标词 · 已用 ${lesson.turns.flatMap{it.matchedWords}.toSet().size} / ${lesson.plan.words.size}")
            lesson.plan.words.forEach{word->Text("${if(lesson.turns.any{word.word in it.matchedWords})"✓" else "○"} ${word.word} · ${word.meaning}")}
            Text("课程中开口记为引导使用；看提示后开口记为辅助朗读。文字输入不会提升开口等级。",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(onClick={tasks=false}){Text("继续对话")}})
    if(custom)WordbookLessonDialog(container,{custom=false}){selected=it;custom=false}

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LessonReportView(report:LessonReport,container:EloiseAppContainer,modifier:Modifier,
    status:String="已保存的课程记录",onBack:(()->Unit)?,retry:(()->Unit)?=null,onListen:(String)->Unit,
    notice:String?=null,busy:Boolean=false) {
    val words by container.learningRepository.words.collectAsState(initial=emptyList())
    val scope=rememberCoroutineScope()
    var collecting by remember{mutableStateOf(false)}
    var collectionNotice by remember{mutableStateOf<String?>(null)}
    var wordSource by remember{mutableStateOf<Pair<com.eloise.app.core.provider.PronunciationAssessmentResult.Scored,String?>?>(null)}
    var wordTarget by remember{mutableStateOf<WordPracticeTarget?>(null)}
    wordSource?.let{source->com.eloise.app.ui.chat.WordPracticePicker(source.first,source.second,{wordSource=null}){wordSource=null;wordTarget=it}}
    wordTarget?.let{target->com.eloise.app.ui.chat.WordPracticeDialog(container,target){wordTarget=null}}
    Column(modifier.fillMaxSize()) {
        TopAppBar(title={Text("课程结算")},navigationIcon={if(onBack!=null)TextButton(onClick=onBack){Text("返回课程")}})
        LazyColumn(modifier=Modifier.testTag("lesson-report"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            item{Text(report.plan.title,style=MaterialTheme.typography.headlineSmall);Text(status)
                (notice ?: collectionNotice)?.let{Text(it,color=MaterialTheme.colorScheme.primary)}
                Text(if(report.turns.isEmpty())"准备好时再开始，先熟悉场景和词卡也很好。" else "谢谢你完成这次练习，下面回顾你实际说过和写过的表达。")
                if(retry!=null)Button(onClick=retry){Text("重试保存")}
                Text("${lessonDate(report.finishedAt)} · ${if(report.endedEarly)"提前结束" else "已到 15 轮"}")
                Text("${EnglishPracticeLevel.cefr(report.plan.level)} · ${report.turns.size} / 15 轮 · 语音 ${report.turns.count{it.spoken}} · 文字 ${report.turns.count{!it.spoken}}")
                Text("语音中：引导开口 ${report.turns.count{it.spoken && !it.assisted}} · 辅助朗读 ${report.turns.count{it.spoken && it.assisted}}")
                Text("实际用词 ${report.coverage().size} / ${report.plan.words.size} · 开口用词 ${report.coverage(true).size} / ${report.plan.words.size}")}
            item{Text("任务完成情况 · 自评",style=MaterialTheme.typography.titleMedium)
                report.plan.goals.forEachIndexed{i,goal->Text("${if(i in report.checkedGoals)"✓" else "○"} $goal")}}
            item{Text("目标词回顾",style=MaterialTheme.typography.titleMedium)
                report.plan.words.forEach{word->Text("${if(word.word in report.coverage())"✓" else "○"} ${word.word} · ${word.meaning}")}
                TextButton(enabled=!collecting && report.plan.words.any{target->words.none{it.wordLower==target.word}},onClick={scope.launch{
                    collecting=true
                    try {report.plan.words.forEach{word->
                        if(container.database.learningAssetDao().getWord(word.word)==null)container.learningRepository.saveWord(word.word,word.meaning,word.example,report.id)
                    };collectionNotice="目标词已收藏；收藏本身仅记为见过 / 听过"}
                    catch(c:CancellationException){throw c}catch(e:Exception){collectionNotice=e.message}finally{collecting=false}
                }}){Text("收藏未入库目标词")}
                Text("用词统计按实际文本及词形匹配，不代表发音或语义评分。发音结果和已请求的表达建议在下方逐句保留。",style=MaterialTheme.typography.bodySmall)}
            item{Text("对话回看",style=MaterialTheme.typography.titleMedium)
                if(report.turns.isEmpty())Text("本课没有发言记录。")
                Text("备份包含文字结算，不包含录音文件。原声仅在本机文件仍存在时可播放。",style=MaterialTheme.typography.bodySmall)}
            items(report.turns,key={it.id}){turn->Card(Modifier.fillMaxWidth()) {Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("你 · ${if(!turn.spoken)"文字" else if(turn.assisted)"辅助朗读" else "引导开口"}",style=MaterialTheme.typography.labelLarge)
                Text(turn.text)
                turn.pronunciation?.let{score->
                    Text("发音准确度 ${score.overallAccuracy} / 100",style=MaterialTheme.typography.titleMedium)
                    Text(score.wordScores.joinToString(" · "){"${it.word} ${it.accuracyScore}"},style=MaterialTheme.typography.bodySmall)
                    Text("实验性美音参考分；未评估流利度和韵律。",style=MaterialTheme.typography.bodySmall)
                    if(turn.pronunciationReference!=null && turn.pronunciationReference!=turn.text)Text("评分参考：${turn.pronunciationReference}")
                    TextButton(enabled=!busy,onClick={wordSource=score to container.guidedLesson.recording(turn.audioRelativePath)?.path}){Text("逐词练习")}
                }
                if(turn.spoken && turn.pronunciation==null)Text(turn.pronunciationIssue ?: "尚无发音评分结果",style=MaterialTheme.typography.bodySmall)
                turn.expression?.let{assessment->
                    Text("表达参考 · 语法 ${assessment.grammarScore} · 自然度 ${assessment.naturalnessScore}")
                    Text(assessment.explanation)
                    Text("日常口语：${assessment.casual.text}\n${assessment.casual.reason}")
                    Text("进阶表达：${assessment.advanced.text}\n${assessment.advanced.reason}")
                    Text("表达分来自 AI 对文本的分析。",style=MaterialTheme.typography.bodySmall)
                }
                val audio=remember(turn.audioRelativePath){container.guidedLesson.recording(turn.audioRelativePath)}
                if(audio!=null)TextButton(onClick={container.voiceCoordinator.replayUserRecording(audio.path)}){Text("回放我的原声")}
                if(turn.reply.isNotBlank()){Text("Eloise",style=MaterialTheme.typography.labelLarge);Text(turn.reply)
                    TextButton(enabled=!busy,onClick={onListen(turn.reply)}){Text("听参考读音")}}
                turn.replyIssue?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
            }}}
        }
    }
}
private fun lessonDate(time:Long)=SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date(time))

@Composable
fun LessonChatGate(container:EloiseAppContainer,modifier:Modifier,onContinue:()->Unit) {
    val active by container.guidedLesson.active.collectAsState()
    val scope=rememberCoroutineScope()
    Column(modifier.fillMaxSize().padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(40.dp))
        Text("当前有一节课程",style=MaterialTheme.typography.headlineMedium)
        Text(active?.plan?.title.orEmpty())
        Text("进入课程继续练习或查看结算，返回课程列表后即可开始自由聊天。")
        Button(onClick=onContinue){Text("继续课程 / 查看结算")}
        if(active?.phase in setOf(LessonPhase.ACTIVE,LessonPhase.FINAL_REPLY))TextButton(onClick={scope.launch{
            container.voiceCoordinator.interruptActiveTurn("lesson_ended");container.guidedLesson.finish();onContinue()
        }}){Text("结束课程并查看结算")}
    }
}
