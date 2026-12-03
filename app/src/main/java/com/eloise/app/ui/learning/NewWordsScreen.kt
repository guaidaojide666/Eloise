package com.eloise.app.ui.learning

import androidx.compose.foundation.layout.*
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
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import java.time.LocalDate
import kotlinx.coroutines.*

@OptIn(ExperimentalLayoutApi::class)
@Composable fun NewWordsScreen(container:EloiseAppContainer,modifier:Modifier=Modifier,onClose:()->Unit){
    val repo=container.wordbooks
    val state by repo.state.collectAsState()
    val words by container.learningRepository.words.collectAsState(initial=emptyList())
    val reviews by remember(container){container.database.reviewDao().observeAll()}.collectAsState(initial=emptyList())
    val id=state.data.selectedId
    val config=state.data.daily[id] ?: WordbookDaily()
    val plan=config.plan
    val members=remember(state,words){repo.selected(words).map{it.word}.toSet()}
    val cards=remember(words){words.map{it.wordLower}.toSet()}
    val reviewIds=remember(reviews){reviews.map{it.reviewId}.toSet()}
    val pending=plan?.words?.filter{plan.status(it.word,members,cards,reviewIds)==NewWordStatus.READY}.orEmpty()
    val complete=plan?.words?.count{plan.status(it.word,members,cards,reviewIds)==NewWordStatus.COMPLETED} ?: 0
    val omitted=(plan?.words?.size ?: 0)-complete-pending.size
    var quotaMenu by remember{mutableStateOf(false)}
    var replace by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    val now by produceState(System.currentTimeMillis()){while(true){value=System.currentTimeMillis();delay(30_000)}}
    val today=java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val scope=rememberCoroutineScope()
    fun perform(block:suspend()->Unit){if(busy)return;scope.launch{busy=true;notice=null;try{block()}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "未能保存，请重试"}finally{busy=false}}}
    fun start(replacePrevious:Boolean=false)=perform{
        val current=container.learningRepository.currentWords()
        val timestamp=System.currentTimeMillis()
        repo.startDaily(id,current,timestamp,LocalDate.now(),replacePrevious)
    }
    Column(modifier.fillMaxSize().testTag("new-words-screen")){
        TopAppBar(title={Text("今日新词",maxLines=1)},navigationIcon={TextButton(onClick=onClose){Text("返回")}})
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(20.dp)){
            Text(repo.selectedName(),style=MaterialTheme.typography.titleMedium)
            Box{
                TextButton(onClick={quotaMenu=true},enabled=!busy,modifier=Modifier.testTag("new-quota")){Text("每日 ${config.quota} 词 ▾")}
                DropdownMenu(quotaMenu,{quotaMenu=false}){WordbookDaily.QUOTAS.forEach{quota->
                    DropdownMenuItem(text={Text("$quota 词")},onClick={quotaMenu=false;perform{repo.setDailyQuota(id,quota)}},modifier=Modifier.testTag("new-quota-$quota"))
                }}
            }
            if(plan!=null){
                Text("${if(plan.date==today.toString())"今天"else plan.date} · 已初学 $complete / ${plan.words.size}",style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("new-progress"))
                if(omitted>0)Text("$omitted 词已加入其他学习或移出词书",style=MaterialTheme.typography.bodySmall)
                if(config.quota!=plan.quota)Text("新数量从下一次计划起生效",style=MaterialTheme.typography.bodySmall)
                if(plan.date!=today.toString())TextButton(onClick={if(pending.isEmpty())start(true)else replace=true},enabled=!busy,modifier=Modifier.testTag("new-start-today")){Text("开始今天的计划")}
                val target=pending.firstOrNull()
                if(target==null){
                    Text(if(plan.words.isEmpty())"这本词书暂无未加入学习的新词"else "这份新词计划已结束",style=MaterialTheme.typography.titleLarge)
                    Text("可以回到学习页继续到期复习或口语练习。",style=MaterialTheme.typography.bodyMedium)
                }else key(plan.id,target.word){
                    var answer by rememberSaveable{mutableStateOf(false)}
                    Card{Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(20.dp)){
                        Text(target.word,style=MaterialTheme.typography.headlineLarge,modifier=Modifier.testTag("new-target"))
                        if(!answer)Button(enabled=!busy,onClick={answer=true},modifier=Modifier.fillMaxWidth().testTag("new-reveal")){Text("看释义")}
                        else {
                            Text(target.meaning.ifBlank{"尚未填写释义"},style=MaterialTheme.typography.bodyLarge)
                            listOf(listOf(1 to "重来",2 to "费力"),listOf(3 to "记住了",4 to "很轻松")).forEach{row->Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                row.forEach{(rating,label)->Button(enabled=!busy,onClick={perform{container.learningRepository.learnNewWord(plan,target,rating)}},modifier=Modifier.weight(1f).testTag("new-rate-$rating")){Text(label)}}
                            }}
                        }
                    }}
                    Text("按本次回忆情况自评，随后安排复习；这不代表已会在口语中使用。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }else{
                Text("初学新词",style=MaterialTheme.typography.headlineSmall)
                Text("开始后固定这份新词计划，随时可以回来继续。",style=MaterialTheme.typography.bodyMedium)
                Button(onClick={start()},enabled=state.ready && !busy && id!="personal",modifier=Modifier.fillMaxWidth().testTag("new-start")){Text("开始今日新词")}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            notice?.let{Text(it,modifier=Modifier.testTag("new-notice"),color=MaterialTheme.colorScheme.error)}
        }
    }
    if(replace)AlertDialog(onDismissRequest={replace=false},title={Text("开始今天的计划？")},text={Text("上次还有 ${pending.size} 个新词未学习。已保存的学习和复习记录会保留。")},confirmButton={TextButton(onClick={replace=false;start(true)}){Text("开始今天")}},dismissButton={TextButton(onClick={replace=false}){Text("继续上次")}})
}
