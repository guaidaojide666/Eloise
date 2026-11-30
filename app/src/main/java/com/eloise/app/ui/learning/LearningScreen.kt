package com.eloise.app.ui.learning

import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassButton as FilledTonalButton
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import com.eloise.app.core.learning.formatStudyDuration
import com.eloise.app.core.learning.FavoritePracticeRules
import com.eloise.app.core.learning.SentencePracticeMode
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.model.WordEvidenceLevel
import com.eloise.app.core.storage.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun evidenceLabel(level: WordEvidenceLevel) = when(level) {
    WordEvidenceLevel.SEEN_HEARD -> "1 · 见过 / 听过"
    WordEvidenceLevel.PROMPTED_READ -> "2 · 辅助朗读"
    WordEvidenceLevel.GUIDED_USED -> "3 · 引导使用"
    WordEvidenceLevel.INDEPENDENT_USED -> "4 · 独立使用"
    WordEvidenceLevel.DELAYED_RECALLED -> "5 · 间隔后调用"
}
private fun dateLabel(time:Long) = SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date(time))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearningScreen(container:EloiseAppContainer,modifier:Modifier=Modifier) {
    var wordbooksOpen by rememberSaveable{mutableStateOf(false)}
    var tab by rememberSaveable {mutableIntStateOf(0)}
    if(wordbooksOpen){WordbookScreen(container,modifier,onReview={tab=1;wordbooksOpen=false}){wordbooksOpen=false};return}
    var daily by rememberSaveable{mutableStateOf(false)}
    if(daily){DailyPracticeScreen(container,modifier){daily=false};return}
    val repository = container.learningRepository
    val study by container.studyTime.time.collectAsState(initial=ConversationStudyTime())
    val allWords by repository.words.collectAsState(initial=emptyList())
    val bookState by container.wordbooks.state.collectAsState()
    val words=remember(allWords,bookState){if(bookState.data.selectedId=="personal")allWords else {
        val members=container.wordbooks.selected(allWords).map{it.word}.toSet();allWords.filter{it.wordLower in members}
    }}
    val sentences by repository.sentences.collectAsState(initial=emptyList())
    val sentencePractices by remember(container){container.database.sentencePracticeDao().observeAll()}.collectAsState(initial=emptyList())
    var sentencePractice by remember{mutableStateOf<Pair<FavoriteSentenceEntity,SentencePracticeMode>?>(null)}
    var sentenceHistory by remember{mutableStateOf<String?>(null)}
    sentencePractice?.let{(sentence,mode)->SentencePracticeDialog(container,sentence,mode){sentencePractice=null}}
    val evidence by repository.evidence.collectAsState(initial=emptyList())
    var addWord by remember {mutableStateOf(false)}
    var edit by remember {mutableStateOf<VocabularyWordEntity?>(null)}
    var delete by remember {mutableStateOf<VocabularyWordEntity?>(null)}
    var notice by remember {mutableStateOf<String?>(null)}
    var busy by remember {mutableStateOf(false)}
    val now by produceState(System.currentTimeMillis()) {while(true){value=System.currentTimeMillis();delay(30_000)}}
    val due = words.filter{it.nextReviewEpochMs <= now}.sortedBy{it.nextReviewEpochMs}
    val scope = rememberCoroutineScope()
    fun perform(block:suspend()->Unit) { scope.launch {busy=true;try{block()}
        catch(c:CancellationException){throw c} catch(e:Exception){notice=e.message} finally{busy=false}} }
    Column(modifier.fillMaxSize()) {
        TopAppBar(colors=TopAppBarDefaults.topAppBarColors(containerColor=Color.Transparent),title={Text("学习")},actions={TextButton(onClick={daily=true},modifier=Modifier.testTag("open-daily-practice")){Text("每日练习",style=MaterialTheme.typography.labelMedium)};LearningBackupControls(container.backupManager);TextButton(onClick={if(bookState.data.selectedId=="personal")addWord=true else wordbooksOpen=true}){Text("添加单词",style=MaterialTheme.typography.labelMedium)}})
        Row(Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=12.dp).testTag("study-time"),horizontalArrangement=Arrangement.spacedBy(24.dp)) {
            listOf("今日对话" to study.todayMs(java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()),
                "累计对话" to study.totalMs).forEach { (label,millis) ->
                Column(Modifier.weight(1f)) {
                    Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatStudyDuration(millis),style=com.eloise.app.ui.theme.EloiseNumericText)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("${container.wordbooks.selectedName()} · 学习中 ${words.size}",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,maxLines=2)
            com.eloise.app.ui.theme.MessageActionButton(onClick={wordbooksOpen=true},modifier=Modifier.testTag("open-wordbooks")){Text("选择／管理词书")}
        }
        Row(Modifier.padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("单词本 ${words.size}","待复习 ${due.size}","收藏句 ${sentences.size}").forEachIndexed { i,label ->
                FilterChip(selected=tab==i,onClick={tab=i;notice=null},label={Text(label)})
            }
        }
        notice?.let{Text(it,Modifier.padding(12.dp),style=MaterialTheme.typography.bodySmall)}
        when(tab) {
            0 -> LazyColumn(contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(words.isEmpty()) item {Text("还没有单词")}
                items(words,key={it.wordLower}){word ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(word.displayWord,style=MaterialTheme.typography.titleLarge)
                            Text(word.chineseMeaning.ifBlank{"尚未填写释义"})
                            Text(if(evidence.none{it.wordLower==word.wordLower})"待学习 · 尚无使用证据"else evidenceLabel(word.highestEvidence),style=MaterialTheme.typography.labelMedium)
                            Text(if(word.nextReviewEpochMs<=now) "现在可复习" else "下次复习 ${dateLabel(word.nextReviewEpochMs)}",style=MaterialTheme.typography.bodySmall)
                            evidence.filter{it.wordLower==word.wordLower}.take(2).forEach { log ->
                                Text("${evidenceLabel(log.evidenceLevel)} · ${dateLabel(log.recordedAtEpochMs)}"+
                                    if(log.contextSentence.isBlank()) "" else "\n${log.contextSentence}",style=MaterialTheme.typography.bodySmall)
                            }
                            Row { TextButton(onClick={edit=word}){Text("编辑释义")};TextButton(onClick={delete=word}){Text("移除单词")} }
                        }
                    }
                }
            }
            1 -> {
                val word = due.firstOrNull()
                if(word==null) Text("本轮复习完成，到期后再来。",Modifier.padding(20.dp))
                else key(word.wordLower,word.nextReviewEpochMs) {
                    var answer by remember {mutableStateOf(false)}
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                        Text("剩余 ${due.size} 个 · FSRS-5",style=MaterialTheme.typography.labelLarge)
                        Text(word.displayWord,style=MaterialTheme.typography.headlineLarge)
                        Text("先回想意思或试着造一句英文，再翻面自评。复习自评不会提升开口使用等级。")
                        if(!answer) Button(onClick={answer=true}){Text("显示答案")}
                        else {
                            Text(word.chineseMeaning.ifBlank{"尚无释义，可先回想你收藏它时的语境。"})
                            evidence.firstOrNull{it.wordLower==word.wordLower}?.let {Text(it.contextSentence)}
                            listOf(listOf(1 to "重来",2 to "费力"),listOf(3 to "记住了",4 to "很轻松")).forEach { row ->
                                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {row.forEach{(grade,label)->
                                    FilledTonalButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={perform{
                                        val plan=repository.review(word.wordLower,word.nextReviewEpochMs,grade)
                                        notice="${word.displayWord} 下次复习：${dateLabel(plan.dueAt)}"
                                    }}){Text(label)}
                                }}
                            }
                        }
                    }
                }
            }
            2 -> LazyColumn(contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(sentences.isEmpty()) item {Text("还没有收藏句")}
                items(sentences,key={it.sentenceId}){sentence ->
                    Card(Modifier.fillMaxWidth()) {Column(Modifier.padding(16.dp)) {
                        Text(sentence.englishText,style=MaterialTheme.typography.bodyLarge)
                        if(sentence.chineseTranslation.isNotBlank())Text(sentence.chineseTranslation)
                        val records=sentencePractices.filter{it.sentenceId==sentence.sentenceId}
                        if(records.isNotEmpty()) {
                            Text("跟读 ${records.count{it.mode==SentencePracticeMode.READ}} · 复述录音 ${records.count{it.mode==SentencePracticeMode.RETELL}}",style=MaterialTheme.typography.labelMedium)
                            TextButton(onClick={sentenceHistory=sentence.sentenceId},modifier=Modifier.testTag("sentence-history-${sentence.sentenceId}")){Text("练习记录")}
                        }
                        Row {
                            TextButton(enabled=FavoritePracticeRules.eligible(sentence.englishText),onClick={sentencePractice=sentence to SentencePracticeMode.READ},modifier=Modifier.testTag("sentence-read-${sentence.sentenceId}")){Text("听与跟读")}
                            TextButton(enabled=FavoritePracticeRules.eligible(sentence.englishText),onClick={sentencePractice=sentence to SentencePracticeMode.RETELL},modifier=Modifier.testTag("sentence-retell-${sentence.sentenceId}")){Text("复述练习")}
                        }
                        if(!FavoritePracticeRules.eligible(sentence.englishText))Text("此句暂不支持开口练习（限 60 词内英文）。",style=MaterialTheme.typography.bodySmall)
                        TextButton(onClick={perform{repository.deleteSentence(sentence.sentenceId)}}){Text(if(records.isEmpty())"取消收藏" else "移除收藏与记录")}
                    }}
                }
            }
        }
    }
    if(addWord) SaveWordDialog(repository,"","wordbook"){addWord=false}
    sentenceHistory?.let{id->AlertDialog(onDismissRequest={sentenceHistory=null},title={Text("练习记录")},text={
        Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("只统计核对后保存的录音，不代表掌握；复述含义未核验。",style=MaterialTheme.typography.bodySmall)
            sentencePractices.filter{it.sentenceId==id}.take(50).forEach{record->
                Text("${if(record.mode==SentencePracticeMode.READ)"跟读" else "复述录音"} · ${dateLabel(record.practicedAtEpochMs)}",style=MaterialTheme.typography.labelLarge)
                Text(record.recognizedText)
                record.accuracy?.let{Text("实验性美音准确度 $it/100",style=MaterialTheme.typography.bodySmall)}
            }
        }
    },confirmButton={TextButton(onClick={sentenceHistory=null}){Text("关闭")}})}
    edit?.let{word->SaveWordDialog(repository,"","wordbook",word.wordLower,word.chineseMeaning){edit=null}}
    delete?.let{word->AlertDialog(onDismissRequest={delete=null},title={Text("移除 ${word.displayWord}？")},
        text={Text("此单词的学习证据和复习记录也会被移除。")},
        confirmButton={TextButton(onClick={delete=null;perform{repository.deleteWord(word.wordLower)}}){Text("移除")}},
        dismissButton={TextButton(onClick={delete=null}){Text("取消")}})}
}
