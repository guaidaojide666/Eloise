package com.eloise.app.ui.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.MessageActionButton
import kotlinx.coroutines.*

@Composable
fun WordbookLessonDialog(container:EloiseAppContainer,onClose:()->Unit,onGenerated:(LessonPlan)->Unit) {
    val book by container.wordbooks.state.collectAsState();val config by container.liveConfig.collectAsState()
    val learning by container.learningRepository.words.collectAsState(initial=null)
    val entries=remember(book,learning){container.wordbooks.selected(learning.orEmpty())}
    var chosen by remember(book.data.selectedId){mutableStateOf<List<BookWord>>(emptyList())}
    var offset by remember(book.data.selectedId){mutableIntStateOf(0)};var search by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    var job by remember{mutableStateOf<Job?>(null)};val scope=rememberCoroutineScope()
    var initialized by remember(book.data.selectedId){mutableStateOf(false)}
    LaunchedEffect(book.ready,book.data.selectedId,entries,learning){if(!initialized && learning!=null && entries.isNotEmpty()){chosen=WordbookCourseSelection.pick(entries,learning.orEmpty(),System.currentTimeMillis(),offset);initialized=true}}
    val level=config.spokenLevel;val name=container.wordbooks.selectedName()
    AlertDialog(onDismissRequest={job?.cancel();onClose()},title={Text("按词书生成口语课")},text={
        Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("词汇范围：$name",Modifier.testTag("course-vocabulary-source"))
            Text("口语难度：${EnglishPracticeLevel.cefr(level)}",Modifier.testTag("course-speaking-level"))
            Text("自动优先到期词和未加入学习的词，选择 5–6 个。将发送所选单词和释义给已配置的聊天模型。",style=MaterialTheme.typography.bodySmall)
            Row{MessageActionButton(enabled=!busy && learning!=null && entries.size>=5,onClick={offset+=6;chosen=WordbookCourseSelection.pick(entries,learning.orEmpty(),System.currentTimeMillis(),offset)},modifier=Modifier.testTag("course-change-words")){Text("换一组")}
                TextButton(enabled=!busy,onClick={chosen=emptyList()}){Text("清空选择")}}
            Text("已选 ${chosen.size}/6：${chosen.joinToString{it.word}}",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("course-selected-words"))
            OutlinedTextField(search,{search=it},singleLine=true,label={Text("查找词书中的词")},enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("course-word-search"))
            val shown=entries.filter{search.isBlank() || it.word.contains(search.trim(),true) || it.meaning.contains(search.trim())}.take(100)
            LazyColumn(Modifier.heightIn(max=230.dp)){
                items(shown,key={it.word}){word->Row(Modifier.fillMaxWidth()){
                    Checkbox(chosen.any{it.word==word.word},enabled=!busy && (chosen.size<6 || chosen.any{it.word==word.word}),onCheckedChange={checked->
                        chosen=if(checked)chosen+word else chosen.filterNot{it.word==word.word}
                    },modifier=Modifier.testTag("course-word-${word.word}"))
                    Text("${word.word} · ${word.meaning}",Modifier.padding(top=12.dp),maxLines=2)
                }}
                if(entries.isEmpty())item{Text("这本词书还没有词，可先在词书中添加。")}
            }
            error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("course-generation-error"))}
        }
    },confirmButton={MessageActionButton(enabled=book.ready && !busy && chosen.size in 5..6,onClick={
        val targets=chosen.toList();val spoken=level;busy=true;error=null
        job=scope.launch{try{
            val plan=container.lessonGenerator.generate(targets.map{it.target()},spoken)
            currentCoroutineContext().ensureActive();onGenerated(plan)
        }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message ?: "生成失败，请重试"}finally{busy=false}}
    },modifier=Modifier.testTag("wordbook-generate-course")){Text(if(busy)"生成中…" else "生成课程")}},
        dismissButton={MessageActionButton(onClick={job?.cancel();onClose()}){Text(if(busy)"取消生成" else "取消")}})
}
