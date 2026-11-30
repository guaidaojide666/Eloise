package com.eloise.app.ui.learning

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DailyPracticeScreen(container:EloiseAppContainer,modifier:Modifier=Modifier,onBack:()->Unit) {
    val store=container.dailyPractice
    val loaded by store.state.collectAsState()
    val words by container.learningRepository.words.collectAsState(initial=emptyList())
    val reviews by remember(container){container.database.reviewDao().observeAll()}.collectAsState(initial=emptyList())
    val reports by remember(container){container.database.lessonReportDao().observeAll()}.collectAsState(initial=emptyList())
    val config by container.liveConfig.collectAsState()
    val active by container.guidedLesson.active.collectAsState()
    val pending by container.guidedLesson.pending.collectAsState()
    val books by container.wordbooks.state.collectAsState()
    val now by produceState(System.currentTimeMillis()){while(true){value=System.currentTimeMillis();delay(30_000)}}
    val today=java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val plan=loaded.checkpoint.forDate(today)
    var configure by rememberSaveable{mutableStateOf(false)}
    var course by rememberSaveable{mutableStateOf(false)}
    var reviewWord by rememberSaveable{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    var chooseCourse by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun perform(block:suspend()->Unit){scope.launch{busy=true;notice=null
        try{block()}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "操作失败，请重试"}finally{busy=false}}}
    LaunchedEffect(store){try{store.load()}catch(c:CancellationException){throw c}catch(_:Exception){notice="每日练习读取失败，可重新生成；原学习记录保留。"}}
    // Bind only the course created from this plan, never an unrelated saved report.
    LaunchedEffect(plan?.id,active?.id){
        if(plan!=null && active?.plan?.id==plan.lessonPlan().id && plan.courseRunId!=active?.id) {
            try{store.attachCourse(plan.id,checkNotNull(active))}
            catch(c:CancellationException){throw c}catch(_:Exception){notice="课程进度关联未保存，请返回后重试。"}
        }
    }
    fun back(){
        if(course){perform{
            container.realtimeChat.stopAndJoin();container.voiceCoordinator.interruptActiveTurn("daily_course_back")
            if(active?.phase==LessonPhase.FINISHED && active?.plan?.id==plan?.lessonPlan()?.id) {
                check(container.voiceCoordinator.startNewConversation()){"聊天未能保存，请重试"}
                container.guidedLesson.closeIfSaved()
            }
            course=false
        }}
        else if(reviewWord!=null)reviewWord=null else onBack()
    }
    BackHandler{back()}
    if(course && plan!=null) {
        Column(modifier.fillMaxSize()) {
            TextButton(onClick={back()},modifier=Modifier.testTag("daily-course-back")){Text("返回每日练习")}
            LessonScreen(container,Modifier.weight(1f),initialPlan=plan.lessonPlan(),onExit={course=false})
        }
        return
    }
    val target=plan?.words?.firstOrNull{it.word==reviewWord}
    val current=words.firstOrNull{it.wordLower==reviewWord}
    val status=if(plan!=null && target!=null)plan.wordStatus(target,current,reviews,now) else null
    Column(modifier.fillMaxSize().testTag("daily-practice")) {
        TopAppBar(title={Text(if(reviewWord==null)"每日练习" else "到期词复习")},navigationIcon={TextButton(onClick={back()}){Text("返回")}},actions={
            if(reviewWord==null)TextButton(enabled=!busy && active==null && pending==null,onClick={configure=true},modifier=Modifier.testTag("daily-adjust")){Text(if(plan==null)"设置" else "调整")}
        })
        notice?.let{Text(it,Modifier.padding(horizontal=20.dp),color=MaterialTheme.colorScheme.error)}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(reviewWord!=null) {
            if(plan!=null && target!=null && current!=null && status==DailyWordStatus.READY)key(plan.id,target.word,target.dueAt) {
                var answer by rememberSaveable{mutableStateOf(false)}
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    Text(current.displayWord,style=MaterialTheme.typography.headlineLarge)
                    if(!answer)Button(onClick={answer=true},modifier=Modifier.testTag("daily-show-answer")){Text("显示答案")}
                    else {
                        Text(current.chineseMeaning.ifBlank{"尚无释义，可回想收藏时的语境。"})
                        Text("回想后自评；不会提升开口使用等级。",style=MaterialTheme.typography.bodySmall)
                        listOf(listOf(1 to "重来",2 to "费力"),listOf(3 to "记住了",4 to "很轻松")).forEach{row->
                            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){row.forEach{(grade,label)->
                                Button(enabled=!busy,modifier=Modifier.weight(1f).testTag("daily-grade-$grade"),onClick={perform{
                                    container.learningRepository.review(target.word,target.dueAt,grade);reviewWord=null
                                }}){Text(label)}
                            }}
                        }
                    }
                }
            } else Text("此卡已复习、跳过或发生变化，请返回查看。",Modifier.padding(20.dp))
        } else if(plan==null) {
            Column(Modifier.padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Text("${today.monthValue} 月 ${today.dayOfMonth} 日",style=MaterialTheme.typography.titleLarge)
                Text("按你的时间，安排到期词和一段角色对话。")
                Button(enabled=!busy,onClick={configure=true},modifier=Modifier.testTag("daily-create")){Text("安排今天的练习")}
            }
        } else {
            val statuses=plan.words.associateWith{plan.wordStatus(it,words.firstOrNull{w->w.wordLower==it.word},reviews,now)}
            val saved=plan.savedCourse(reports)
            LazyColumn(contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp),modifier=Modifier.testTag("daily-list")) {
                item {
                    Text("${plan.preferences.purpose.label} · 约 ${plan.preferences.minutes} 分钟",style=MaterialTheme.typography.headlineSmall)
                    Text("${EnglishPracticeLevel.cefr(plan.level)} · 已复习 ${statuses.values.count{it==DailyWordStatus.REVIEWED}} / ${plan.words.size} 词",style=MaterialTheme.typography.bodyMedium)
                    Text("复习词书：${plan.wordbook?.name ?: "全部学习卡（旧安排）"}",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("daily-book-source"))
                    Text("时间为估计，可跳过，也可提前结算课程。",style=MaterialTheme.typography.bodySmall)
                }
                if(plan.words.isEmpty())item{Text("没有到期词，今天直接练对话。",style=MaterialTheme.typography.bodyMedium)}
                items(plan.words,key={it.word}){word->
                    val wordState=statuses.getValue(word)
                    Card(Modifier.fillMaxWidth().testTag("daily-word-${word.word}")){Column(Modifier.padding(16.dp)) {
                        Text(words.firstOrNull{it.wordLower==word.word}?.displayWord ?: word.word,style=MaterialTheme.typography.titleLarge)
                        Text(when(wordState){DailyWordStatus.READY->"约 1 分钟 · 到期复习";DailyWordStatus.REVIEWED->"已复习";DailyWordStatus.SKIPPED->"已跳过";DailyWordStatus.UNAVAILABLE->"单词或排期已变化"},style=MaterialTheme.typography.bodySmall)
                        Row {
                            if(wordState==DailyWordStatus.READY)TextButton(enabled=!busy,onClick={reviewWord=word.word},modifier=Modifier.testTag("daily-review-${word.word}")){Text("复习")}
                            if(wordState!=DailyWordStatus.REVIEWED)TextButton(enabled=!busy,onClick={perform{store.skipWord(plan.id,word.word,wordState!=DailyWordStatus.SKIPPED)}},modifier=Modifier.testTag("daily-skip-${word.word}")){Text(if(wordState==DailyWordStatus.SKIPPED)"恢复" else "跳过")}
                        }
                    }}
                }
                item{Card(Modifier.fillMaxWidth().testTag("daily-course")){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text(plan.lessonPlan().title,style=MaterialTheme.typography.titleLarge)
                    if(plan.courseRunId==null)Box{
                        TextButton(enabled=!busy && active==null && pending==null,onClick={chooseCourse=true},modifier=Modifier.testTag("daily-change-course")){Text("换一课")}
                        DropdownMenu(expanded=chooseCourse,onDismissRequest={chooseCourse=false}){
                            LessonCatalog.plans(plan.level).forEach{option->DropdownMenuItem(text={Text(option.title)},
                                modifier=Modifier.testTag("daily-course-choice-${option.id}"),onClick={chooseCourse=false;perform{
                                    check(container.guidedLesson.active.value==null && container.guidedLesson.pending.value==null){"请先处理当前课程"}
                                    store.changeCourse(plan.id,option)
                                }})}
                        }
                    }
                    Text(when {saved!=null && saved.turns.isEmpty()->"已保存空结算 · 尚未练习";saved?.endedEarly==true->"已提前结算 · ${saved.turns.size} 次发言";saved!=null->"已结算 · ${saved.turns.size} 次发言";plan.courseSkipped->"已跳过";else->"约 ${plan.lessonMinutes} 分钟 · 含六词预热"},style=MaterialTheme.typography.bodySmall)
                    if((saved==null && !plan.courseSkipped) || active?.plan?.id==plan.lessonPlan().id) {
                        TextButton(enabled=!busy && (active==null || active?.plan?.id==plan.lessonPlan().id),onClick={course=true},modifier=Modifier.testTag("daily-start-course")){Text(if(active?.plan?.id==plan.lessonPlan().id){if(saved==null)"继续课程" else "查看结算"} else "进入课程")}
                        if(active!=null && active?.plan?.id!=plan.lessonPlan().id)Text("请先结束当前课程。",style=MaterialTheme.typography.bodySmall)
                    }
                    if(saved==null)TextButton(enabled=!busy && active?.plan?.id!=plan.lessonPlan().id,onClick={perform{store.skipCourse(plan.id,!plan.courseSkipped)}},modifier=Modifier.testTag("daily-skip-course")){Text(if(plan.courseSkipped)"恢复课程" else "跳过课程")}
                }}}
            }
        }
    }
    if(configure) {
        var purpose by rememberSaveable{mutableStateOf(loaded.checkpoint.preferences.purpose)}
        var minutes by rememberSaveable{mutableIntStateOf(loaded.checkpoint.preferences.minutes)}
        AlertDialog(onDismissRequest={if(!busy)configure=false},title={Text("安排练习")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                DailyPurpose.entries.forEach{item->FilterChip(selected=purpose==item,onClick={purpose=item},label={Text(item.label)},modifier=Modifier.testTag("daily-purpose-${item.name}"))}
                Text("可投入时间")
                listOf(listOf(5,10),listOf(15,20)).forEach{row->Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){row.forEach{n->
                    FilterChip(selected=minutes==n,onClick={minutes=n},label={Text("$n 分钟")},modifier=Modifier.testTag("daily-minutes-$n"))
                }}}
                Text("沿用 ${EnglishPracticeLevel.cefr(config.spokenLevel)}。${if(plan!=null)"将重新安排待办，已保存的复习和结算保留。" else "实际用时会因对话而变化。"}",style=MaterialTheme.typography.bodySmall)
                Text("词书：${container.wordbooks.selectedName()} · 口语 ${EnglishPracticeLevel.cefr(config.spokenLevel)}",style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={TextButton(enabled=!busy && active==null && pending==null && books.ready,onClick={perform{
            // Read fresh database values; never plan from the initial empty UI flow.
            val snapshot=container.wordbooks.state.value;check(snapshot.ready){"请等待词书读取完成"}
            val all=container.database.learningAssetDao().getAllWords()
            val selected=container.wordbooks.selected(all).map{it.word}.toSet()
            val book=DailyBookSnapshot(snapshot.data.selectedId,container.wordbooks.selectedName())
            check(snapshot==container.wordbooks.state.value){"词书已变化，请重新安排"}
            val level=container.liveConfig.value.spokenLevel;val date=LocalDate.now()
            val chosen=DailyCourseSelection.pick(level,purpose,container.database.lessonReportDao().getAll(),date)
            store.generate(DailyPreferences(purpose,minutes),level,all.filter{it.wordLower in selected},container.database.reviewDao().getAll(),System.currentTimeMillis(),date,book,chosen)
            course=false;reviewWord=null;configure=false
        }},modifier=Modifier.testTag("daily-confirm")){Text("安排")}},dismissButton={TextButton(enabled=!busy,onClick={configure=false}){Text("取消")}})
    }
}
