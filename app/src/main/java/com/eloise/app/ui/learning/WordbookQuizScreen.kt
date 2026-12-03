package com.eloise.app.ui.learning

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*

@Composable fun WordbookQuizScreen(container:EloiseAppContainer,modifier:Modifier=Modifier,mode:WordQuizMode=WordQuizMode.MEANING,onClose:()->Unit){
    BackHandler(onBack=onClose)
    val repo=container.wordbooks;val state by repo.state.collectAsState()
    val bookId=state.data.selectedId;val run=state.data.practice.run(bookId,mode)
    val spelling=mode!=WordQuizMode.MEANING
    val dictation=mode==WordQuizMode.DICTATION
    var count by rememberSaveable(bookId,mode){mutableIntStateOf(if(run!=null && run.questions.size<=5)5 else 10)}
    var menu by remember{mutableStateOf(false)}
    var history by remember{mutableStateOf(false)}
    var info by remember{mutableStateOf(false)}
    var replace by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope();val list=rememberLazyListState()
    val keyboard=LocalSoftwareKeyboardController.current
    val currentIndex=run?.takeUnless{it.complete}?.let{if(it.awaitingNext)it.answers.lastIndex else it.answers.size} ?: -1
    var typed by rememberSaveable(mode,run?.id,currentIndex){mutableStateOf("")}
    val audioPreview=rememberDictationAudio(container,if(dictation)run else null,currentIndex)
    val audio=audioPreview?.state?.collectAsState()?.value ?: WordbookAudioState()
    val audioReady=!dictation || (run!=null && currentIndex in run.played && !audio.busy)
    LaunchedEffect(menu,history,info,replace){if(menu || history || info || replace)audioPreview?.stop()}

    fun perform(block:suspend()->Unit){if(busy)return;scope.launch{busy=true;notice=null;try{block()}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "未能保存，请重试"}finally{busy=false}}}
    fun start(replaceOld:Boolean=false,wrongOnly:Set<String>?=null)=perform{
        repo.startQuiz(bookId,container.learningRepository.currentWords(),count,System.currentTimeMillis(),replaceOld,wrongOnly,mode)
    }
    fun submitSpelling(){
        val current=run ?: return
        val input=typed
        if(busy || input.isBlank() || current.complete || current.awaitingNext || !audioReady)return
        keyboard?.hide()
        perform{if(dictation)repo.answerDictation(bookId,current.id,current.revision,current.answers.size,input,System.currentTimeMillis())
            else repo.answerSpelling(bookId,current.id,current.revision,current.answers.size,input,System.currentTimeMillis())}
    }
    LaunchedEffect(run?.id,run?.answers?.size,run?.awaitingNext){withFrameNanos{};list.scrollToItem(0)}
    Column(modifier.fillMaxSize().testTag("quiz-screen")){
        TopAppBar(title={Text(mode.label,maxLines=1)},navigationIcon={TextButton(onClick=onClose){Text("返回")}},actions={Box{
            IconButton(onClick={menu=true}){Icon(Icons.Default.MoreVert,"${mode.label}管理")}
            DropdownMenu(menu,{menu=false}){
                DropdownMenuItem(text={Text("换一组 · $count 题")},enabled=!busy,onClick={menu=false;if(run!=null && !run.complete)replace=true else start()},modifier=Modifier.testTag("quiz-new-group"))
                listOf(5,10).forEach{n->DropdownMenuItem(text={Text("下一组 $n 题${if(count==n)" ✓"else ""}")},enabled=!busy,onClick={count=n;menu=false},modifier=Modifier.testTag("quiz-next-count-$n"))}
                DropdownMenuItem(text={Text("撤回上一题")},enabled=!busy && run?.answers?.isNotEmpty()==true,onClick={menu=false;run?.let{perform{repo.undoQuiz(bookId,it.id,it.revision,mode)}}},modifier=Modifier.testTag("quiz-menu-undo"))
                DropdownMenuItem(text={Text("练习记录")},onClick={menu=false;history=true},modifier=Modifier.testTag("quiz-history"))
                DropdownMenuItem(text={Text("练习说明")},onClick={menu=false;info=true})
            }
        }})
        LazyColumn(state=list,modifier=Modifier.weight(1f).fillMaxWidth().testTag("quiz-list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
            item{Text(run?.bookName ?: repo.selectedName(),style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("quiz-book"))}
            if(!state.ready)item{
                Text(state.issue ?: "正在读取词书…")
                TextButton(onClick={scope.launch{repo.load()}}){Text("重试")}
            }else if(run==null){
                item{Text(if(dictation)"播放单词后，输入你听到的英文。"else if(spelling)"根据释义和提示，拼写词书中的单词。"else "根据单词，选出词书中的释义。",style=MaterialTheme.typography.bodyMedium)}
                item{Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){listOf(5,10).forEach{n->
                    com.eloise.app.ui.theme.GlassFilterChip(selected=count==n,onClick={count=n},label={Text("$n 题")},modifier=Modifier.testTag("quiz-count-$n"),enabled=!busy)
                }}}
                item{Button(enabled=!busy,onClick={start()},modifier=Modifier.fillMaxWidth().testTag("quiz-start")){Text("开始练习")}}
            }else if(run.complete){
                item{Text("本轮答对 ${run.correctCount} / ${run.questions.size}",style=MaterialTheme.typography.headlineSmall,modifier=Modifier.testTag("quiz-result"))}
                item{Text(if(spelling)"词形核对不代表口语掌握。"else "选义结果不代表口语掌握。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                if(run.wrongWords.isNotEmpty()){
                    item{Text("本轮错词",style=MaterialTheme.typography.titleMedium)}
                    run.answers.indices.filterNot{run.correctAt(it)}.forEach{index->item(key=run.questions[index].word){
                        val q=run.questions[index]
                        Card{Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Text(q.word,style=MaterialTheme.typography.titleLarge)
                            Text(q.choices[q.correct],style=MaterialTheme.typography.bodyMedium)
                            if(spelling)Text("你的输入：${run.answers[index].typed}",style=MaterialTheme.typography.bodySmall)
                        }}
                    }}
                    item{Button(enabled=!busy,onClick={start(wrongOnly=run.wrongWords.toSet())},modifier=Modifier.fillMaxWidth().testTag("quiz-retry-wrong")){Text("重练错词")}}
                }
                item{Button(enabled=!busy,onClick={start()},modifier=Modifier.fillMaxWidth().testTag("quiz-restart")){Text("再练一组 · $count 题")}}
                item{TextButton(enabled=!busy,onClick={perform{repo.undoQuiz(bookId,run.id,run.revision,mode)}},modifier=Modifier.testTag("quiz-undo")){Text("撤回上一题")}}
            }else{
                val index=if(run.awaitingNext)run.answers.lastIndex else run.answers.size
                val question=run.questions[index]
                item{Text("${index+1} / ${run.questions.size}",style=MaterialTheme.typography.labelLarge,modifier=Modifier.testTag("quiz-progress"))}
                if(dictation){
                    item{Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        Button(enabled=!busy && !audio.busy,onClick={audioPreview?.start(question.word)},modifier=Modifier.testTag("dictation-play")){Text("播放")}
                        Button(enabled=!busy && !audio.busy,onClick={audioPreview?.start(question.word,.8)},modifier=Modifier.testTag("dictation-play-slow")){Text("慢速播放")}
                    }}
                    if(audio.busy)item{TextButton(onClick={audioPreview?.stop()},modifier=Modifier.testTag("dictation-stop")){Text("停止")}}
                    if(audio.preparing)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                    item{Text(when{audio.preparing->"正在准备音频…";audio.playing->"正在播放…";index in run.played->"已播放，可重听";else->"先播放，再核对输入"},style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("dictation-status"))}
                    audio.error?.let{message->item{Text(message,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("dictation-error"))}}
                }else if(spelling){
                    item{Text(question.choices[0],style=MaterialTheme.typography.bodyLarge,modifier=Modifier.testTag("spelling-prompt"))}
                    item{Text("${SpellingRules.hint(question.word)} · ${SpellingRules.letters(question.word)} 个字母",style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("spelling-hint"))}
                }else item{Text(question.word,style=MaterialTheme.typography.headlineLarge,modifier=Modifier.testTag("quiz-word"))}
                if(!run.awaitingNext && spelling){
                    item{OutlinedTextField(value=typed,onValueChange={typed=it.take(80)},enabled=!busy,singleLine=true,
                        label={Text(if(dictation)"英文听写"else "英文拼写")},textStyle=MaterialTheme.typography.bodyLarge,
                        keyboardOptions=KeyboardOptions(capitalization=KeyboardCapitalization.None,autoCorrectEnabled=false,keyboardType=KeyboardType.Ascii,imeAction=ImeAction.Done),
                        keyboardActions=KeyboardActions(onDone={submitSpelling()}),modifier=Modifier.fillMaxWidth().testTag("spelling-input"))}
                    item{Button(enabled=!busy && typed.isNotBlank() && audioReady,onClick={submitSpelling()},modifier=Modifier.fillMaxWidth().testTag("spelling-submit")){Text(if(dictation)"核对听写"else "核对拼写")}}
                }else if(!run.awaitingNext){
                    question.choices.forEachIndexed{choice,meaning->item(key="choice-$choice"){
                        Button(enabled=!busy,onClick={perform{repo.answerQuiz(bookId,run.id,run.revision,index,choice,System.currentTimeMillis())}},modifier=Modifier.fillMaxWidth().testTag("quiz-choice-$choice")){
                            Row(Modifier.fillMaxWidth().padding(vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                Text(('A'+choice).toString(),style=MaterialTheme.typography.labelLarge)
                                Text(meaning,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }}
                }else{
                    val selected=run.answers[index].choice
                    val correct=run.correctAt(index)
                    item{Text(if(correct){if(dictation)"听写匹配"else if(spelling)"拼写正确"else "答对了"}else{if(spelling)"与本题词形不一致"else "本题选错了"},style=MaterialTheme.typography.titleLarge,
                        color=if(correct)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,modifier=Modifier.testTag("quiz-feedback"))}
                    item{Card{Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        if(spelling){
                            Text("词书词形",style=MaterialTheme.typography.labelMedium)
                            Text(question.word,style=MaterialTheme.typography.headlineSmall,modifier=Modifier.testTag("spelling-answer"))
                            Text("你的输入：${run.answers[index].typed}",style=MaterialTheme.typography.bodyLarge,modifier=Modifier.testTag("spelling-submitted"))
                            if(dictation)Text(question.choices[0].ifBlank{"暂无释义"},style=MaterialTheme.typography.bodyMedium)
                        }else{
                            Text("词书释义",style=MaterialTheme.typography.labelMedium)
                            Text(question.choices[question.correct],style=MaterialTheme.typography.bodyLarge)
                            if(!correct){Text("你选择的释义",style=MaterialTheme.typography.labelMedium);Text(question.choices[selected],style=MaterialTheme.typography.bodyMedium)}
                        }
                    }}}
                    item{Button(enabled=!busy,onClick={perform{repo.nextQuiz(bookId,run.id,run.revision,mode)}},modifier=Modifier.fillMaxWidth().testTag("quiz-next")){Text(if(index==run.questions.lastIndex)"查看结果"else "下一题")}}
                }
                if(run.answers.isNotEmpty())item{TextButton(enabled=!busy,onClick={perform{repo.undoQuiz(bookId,run.id,run.revision,mode)}},modifier=Modifier.testTag("quiz-undo")){Text(if(run.awaitingNext)"撤回本题"else "撤回上一题")}}
            }
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            notice?.let{message->item{Text(message,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("quiz-notice"))}}
        }
    }
    if(replace)AlertDialog(onDismissRequest={replace=false},title={Text("换一组题目？")},text={Text("本轮尚未结束。已提交的作答会保留在记录中，未作答的题不计成绩。")},confirmButton={TextButton(onClick={replace=false;start(true)}){Text("换一组")}},dismissButton={TextButton(onClick={replace=false}){Text("继续本轮")}})
    if(info)AlertDialog(onDismissRequest={info=false},title={Text(mode.label)},text={
        Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState())){Text((if(dictation)"仅点击播放时使用当前语音服务，外接服务可能产生费用，可复用已缓存音频。播放失败或取消不会记作答。提交前不显示词形、释义或首字母；同音词或音频不清可重听／撤回。播放器输出过音频后才可核对，不代表听懂。\n\n未提交输入只在当前页面及旋转时保留，重启不会自动播放。"else if(spelling)"根据词书释义、首字母和字母数核对词形。忽略大小写、两端空格及常见撇号／连字符差异，不自动纠正错字或互认同义词、英美变体。释义可能有歧义，可撤回；未提交输入只在当前页面及旋转时保留。"
            else "选项使用当前词书的原有释义，已过滤可检测的重复释义，仍可能有近义歧义，可撤回作答。")+
            "\n\n每轮材料固定，已提交作答随词书备份保存，退出后可继续。三种模式分别保存进度和错词，共用最近 20 轮历史容量。不修改 FSRS、新词计划或开口证据。")}
    },confirmButton={TextButton(onClick={info=false}){Text("关闭")}})
    if(history)AlertDialog(onDismissRequest={history=false},title={Text(when(mode){WordQuizMode.DICTATION->"听写记录";WordQuizMode.SPELLING->"拼写记录";else->"选义记录"})},text={
        Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            val runs=state.data.practice.runs(bookId,mode)
            if(runs.isEmpty() || runs.all{it.answers.isEmpty()})Text("还没有已提交的作答")
            runs.filter{it.answers.isNotEmpty()}.forEach{saved->
                Text(SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date(saved.startedAt)),style=MaterialTheme.typography.labelMedium)
                Text("答对 ${saved.correctCount} / 已答 ${saved.answers.size} · ${if(saved.answers.size==saved.questions.size)"已答完"else "未完成"}",style=MaterialTheme.typography.bodyMedium)
            }
            val mistakes=state.data.practice.mistakes(bookId,mode)
            if(mistakes.isNotEmpty()){
                Text("保留记录内的错词",style=MaterialTheme.typography.titleMedium)
                mistakes.toList().sortedWith(compareByDescending<Pair<String,Int>>{it.second}.thenBy{it.first}).take(30).forEach{(word,n)->Text("$word · 错 $n 次",modifier=Modifier.testTag("quiz-mistake-$word"))}
            }
        }
    },confirmButton={TextButton(onClick={history=false}){Text("关闭")}})
}
