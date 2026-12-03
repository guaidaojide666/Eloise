package com.eloise.app.ui.learning

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.core.storage.ConversationStudyTime
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay

@Composable
fun LearningScreen(container:EloiseAppContainer,modifier:Modifier=Modifier) {
    var page by rememberSaveable{mutableStateOf("home")}
    BackHandler(enabled=page!="home"){page="home"}
    when(page){
        "books"->{WordbookScreen(container,modifier,onReview={page="review"}){page="home"};return}
        "dictation"->{WordbookQuizScreen(container,modifier,WordQuizMode.DICTATION){page="home"};return}
        "spelling"->{WordbookQuizScreen(container,modifier,WordQuizMode.SPELLING){page="home"};return}
        "quiz"->{WordbookQuizScreen(container,modifier){page="home"};return}
        "new"->{NewWordsScreen(container,modifier){page="home"};return}
        "oral"->{DailyPracticeScreen(container,modifier){page="home"};return}
        "cards","review","sentences"->{LearningLibraryScreen(container,modifier,initialTab=when(page){"review"->1;"sentences"->2;else->0}){page="home"};return}
    }
    val bookState by container.wordbooks.state.collectAsState()
    val config by container.liveConfig.collectAsState()
    val allWords by container.learningRepository.words.collectAsState(initial=emptyList())
    val reviews by remember(container){container.database.reviewDao().observeAll()}.collectAsState(initial=emptyList())
    val study by container.studyTime.time.collectAsState(initial=ConversationStudyTime())
    val now by produceState(System.currentTimeMillis()){while(true){value=System.currentTimeMillis();delay(30_000)}}
    val today=Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
    val id=bookState.data.selectedId
    val members=remember(bookState,allWords){container.wordbooks.selected(allWords).map{it.word}.toSet()}
    val plan=bookState.data.daily[id]?.plan
    val dailyQuota=bookState.data.daily[id]?.quota ?: 20
    val cards=remember(allWords){allWords.map{it.wordLower}.toSet()}
    val reviewIds=remember(reviews){reviews.map{it.reviewId}.toSet()}
    val completed=plan?.words?.count{plan.status(it.word,members,cards,reviewIds)==NewWordStatus.COMPLETED} ?: 0
    val pending=plan?.words?.count{plan.status(it.word,members,cards,reviewIds)==NewWordStatus.READY} ?: 0
    val available=members.count{it !in cards}
    val due=allWords.count{it.wordLower in members && it.nextReviewEpochMs<=now}
    var menu by remember{mutableStateOf(false)}
    var backups by remember{mutableStateOf(false)}
    var add by remember{mutableStateOf(false)}
    Column(modifier.fillMaxSize().testTag("learning-home")){
        TopAppBar(title={Text("学习",maxLines=1)},actions={Box{
            IconButton(onClick={menu=true}){Icon(Icons.Default.MoreVert,"学习管理")}
            DropdownMenu(menu,{menu=false}){
                DropdownMenuItem(text={Text("听写练习")},onClick={menu=false;page="dictation"},modifier=Modifier.testTag("learning-dictation"))
                DropdownMenuItem(text={Text("拼写练习")},onClick={menu=false;page="spelling"},modifier=Modifier.testTag("learning-spelling"))
                DropdownMenuItem(text={Text("选义练习")},onClick={menu=false;page="quiz"},modifier=Modifier.testTag("learning-quiz"))
                DropdownMenuItem(text={Text("单词卡")},onClick={menu=false;page="cards"},modifier=Modifier.testTag("learning-library"))
                DropdownMenuItem(text={Text("收藏句")},onClick={menu=false;page="sentences"},modifier=Modifier.testTag("learning-sentences"))
                DropdownMenuItem(text={Text("添加单词")},onClick={menu=false;add=true})
                DropdownMenuItem(text={Text("学习备份")},onClick={menu=false;backups=true})
            }
            LearningBackupControls(container.backupManager,menuOpen=backups,onMenuDismiss={backups=false})
        }})
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
            TextButton(onClick={page="books"},enabled=bookState.ready,modifier=Modifier.fillMaxWidth().testTag("open-wordbooks"),contentPadding=PaddingValues(vertical=8.dp)){
                Text(container.wordbooks.selectedName(),Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurface)
                Text("词书 ›",style=MaterialTheme.typography.labelMedium)
            }
            Card{
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    LearningTask("今日新词",when{
                        id=="personal"->"选择一本词书开始"
                        plan==null->"每天 $dailyQuota 词"
                        plan.date!=today.toString()->"上次计划 · $completed / ${plan.words.size}"
                        else->"已初学 $completed / ${plan.words.size}"
                    },"learning-new-words"){page=if(id=="personal")"books"else "new"}
                    HorizontalDivider(color=MaterialTheme.colorScheme.onSurface.copy(alpha=.12f))
                    LearningTask("待复习","$due 词","learning-review"){page="review"}
                    HorizontalDivider(color=MaterialTheme.colorScheme.onSurface.copy(alpha=.12f))
                    LearningTask("口语练习","${listOf("A1","A2","B1","B2","C1","C2")[config.spokenLevel.coerceIn(1,6)-1]} 口语","open-daily-practice"){page="oral"}
                    Spacer(Modifier.height(8.dp))
                    val next=when{plan!=null && pending>0->"new";due>0->"review";id!="personal" && (plan==null || plan.date!=today.toString()) && available>0->"new";else->"oral"}
                    Button(onClick={page=next},enabled=bookState.ready,modifier=Modifier.fillMaxWidth().testTag("learning-continue")){
                        Text(when(next){"new"->if(plan==null)"开始今日新词"else "继续新词";"review"->"继续复习";else->"开始口语练习"})
                    }
                }
            }
            Row(Modifier.fillMaxWidth().testTag("study-time"),horizontalArrangement=Arrangement.spacedBy(20.dp)){
                listOf("今日对话" to study.todayMs(today),"累计对话" to study.totalMs).forEach{(label,time)->Column(Modifier.weight(1f)){
                    Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatStudyDuration(time),style=com.eloise.app.ui.theme.EloiseNumericText)
                }}
            }
        }
    }
    if(add)SaveWordDialog(container.learningRepository,"","wordbook"){add=false}
}

@Composable private fun LearningTask(title:String,detail:String,tag:String,onClick:()->Unit){
    TextButton(onClick=onClick,modifier=Modifier.fillMaxWidth().testTag(tag),contentPadding=PaddingValues(vertical=12.dp)){
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurface,maxLines=1)
        Text(detail,Modifier.weight(1f).padding(horizontal=8.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
        Text("›",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
