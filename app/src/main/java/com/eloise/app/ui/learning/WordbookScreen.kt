package com.eloise.app.ui.learning

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import com.eloise.app.ui.theme.GlassPanel
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import com.eloise.app.ui.theme.MessageActionButton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import com.eloise.app.core.storage.VocabularyWordEntity
import java.util.Locale

@Composable
fun WordbookScreen(container:EloiseAppContainer,modifier:Modifier=Modifier,onReview:()->Unit={},onClose:()->Unit) {
    val browsing by container.wordbookBrowsing.state.collectAsState()
    val books by container.wordbooks.state.collectAsState()
    val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){container.wordbookBrowsing.load()}
    if(!browsing.loaded){
        Column(modifier.fillMaxSize()){
            com.eloise.app.ui.theme.GlassTopAppBar(title={Text("词书")},navigationIcon={TextButton(onClick=onClose){Text("返回")}})
            Text(browsing.issue ?: "正在恢复浏览位置…",Modifier.padding(20.dp))
            if(browsing.issue!=null)TextButton(onClick={scope.launch{container.wordbookBrowsing.load()}}){Text("重试")}
        }
    }else key(books.data.selectedId){WordbookScreenContent(container,modifier,onReview,onClose)}
}

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class,FlowPreview::class)
@Composable
private fun WordbookScreenContent(container:EloiseAppContainer,modifier:Modifier=Modifier,onReview:()->Unit={},onClose:()->Unit) {
    val repo=container.wordbooks;val state by repo.state.collectAsState();val learningLoaded by remember(container){container.learningRepository.words.map{it as List<VocabularyWordEntity>?}}.collectAsState(initial=null)
    val learning=learningLoaded.orEmpty()
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    val id=state.data.selectedId;val name=repo.selectedName();val entries=remember(state,learning){repo.selected(learning)}
    val browsingState by container.wordbookBrowsing.state.collectAsState()
    val initialBrowse=remember{container.wordbookBrowsing.get(id)}
    var picker by remember{mutableStateOf(false)};var menu by remember{mutableStateOf(false)};var search by rememberSaveable(id){mutableStateOf(initialBrowse.query)}
    var busy by remember{mutableStateOf(false)};var notice by remember{mutableStateOf<String?>(null)}
    var edit by remember{mutableStateOf<BookWord?>(null)};var add by remember{mutableStateOf(false)}
    var naming by remember{mutableStateOf<String?>(null)};var paste by remember{mutableStateOf(false)};var confirm by remember{mutableStateOf<String?>(null)}
    var generating by remember{mutableStateOf(false)}
    var quiz by rememberSaveable{mutableStateOf(false)}
    var quizMode by rememberSaveable{mutableStateOf(WordQuizMode.MEANING)}
    var filter by rememberSaveable{mutableStateOf(initialBrowse.filter)}
    var order by rememberSaveable{mutableStateOf(initialBrowse.order)}
    var hideMeanings by rememberSaveable{mutableStateOf(initialBrowse.hideMeanings)}
    var revealed by rememberSaveable(id,search,hideMeanings){mutableStateOf(emptyList<String>())}
    var detailWord by rememberSaveable(id){mutableStateOf<String?>(null)}
    var removing by remember{mutableStateOf<BookWord?>(null)}
    var letters by remember{mutableStateOf(false)}
    var information by remember{mutableStateOf(false)}
    var batch by remember{mutableStateOf(false)}
    var selecting by rememberSaveable{mutableStateOf(false)}
    var selectedWords by rememberSaveable{mutableStateOf(emptyList<String>())}
    var removeSelection by remember{mutableStateOf<List<String>?>(null)}
    fun finishSelection(){selecting=false;selectedWords=emptyList()}
    fun toggleWord(word:String){
        selectedWords=if(word in selectedWords)selectedWords-word else if(selectedWords.size<200)selectedWords+word else selectedWords
        if(selectedWords.size==200)notice="每次最多选择 200 词"
    }
    BackHandler(enabled=selecting && removeSelection==null){if(!busy)finishSelection()}
    var batchCount by rememberSaveable{mutableIntStateOf(20)}
    val list=rememberLazyListState();val keyboard=LocalSoftwareKeyboardController.current
    val studying=remember(learning){learning.map{it.wordLower}.toSet()}
    val shown=remember(entries,studying,state.data.favorites,state.data.favoriteTimes,search,filter,order){
        WordbookBrowsing.filter(entries,studying,state.data.favorites,search,filter,order,state.data.favoriteTimes)
    }
    val viewKey=listOf(search,filter.name,order.name)
    var previousView by remember{mutableStateOf<List<String>?>(null)}
    var restoring by remember{mutableStateOf(true)}
    LaunchedEffect(viewKey,learningLoaded!=null,state.ready){
        if(learningLoaded==null || !state.ready)return@LaunchedEffect
        val first=previousView==null
        val changed=previousView!=viewKey
        previousView=viewKey
        if(changed && !first)selectedWords=emptyList()
        if(first || changed){
            restoring=true
            withFrameNanos{}
            list.scrollToItem(if(first)initialBrowse.indexIn(shown)else 0,if(first)initialBrowse.offset else 0)
        }
        restoring=false
    }
    fun position()=BookBrowsePosition(search,filter,order,hideMeanings,
        shown.getOrNull(list.firstVisibleItemIndex)?.word,list.firstVisibleItemIndex,list.firstVisibleItemScrollOffset)
    val currentPosition by rememberUpdatedState(position())
    val canSave by rememberUpdatedState(!restoring && learningLoaded!=null && state.ready)
    LaunchedEffect(id){
        snapshotFlow{if(canSave && !list.isScrollInProgress)currentPosition else null}.filterNotNull().distinctUntilChanged()
            .collect{container.wordbookBrowsing.update(id,it)}
    }
    DisposableEffect(id){onDispose{if(canSave)container.wordbookBrowsing.update(id,currentPosition)}}

    var plan by rememberSaveable(stateSaver=Saver<LessonPlan?,String>(
        save={it?.let{plan->com.eloise.app.core.serialization.EloiseJson.instance.encodeToString(plan)}},
        restore={runCatching{com.eloise.app.core.serialization.EloiseJson.instance.decodeFromString<LessonPlan>(it).validated()}.getOrNull()}
    )){mutableStateOf<LessonPlan?>(null)}
    var pendingImport by remember{mutableStateOf<List<BookWord>?>(null)};var restoreDraft by remember{mutableStateOf<String?>(null)}
    var restoreInfo by remember{mutableStateOf("")}
    fun perform(block:suspend()->Unit){if(busy)return;scope.launch{busy=true;notice=null;try{block()}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "操作失败"}finally{busy=false}}}
    val importText=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)perform{
        val words=withContext(Dispatchers.IO){context.contentResolver.openInputStream(uri)!!.use{input->
            val data=readWordbookBytes(input,2*1024*1024);WordbookText.parse(data.toString(Charsets.UTF_8))}}
        pendingImport=words;naming="import"
    }}
    var exportDraft by remember{mutableStateOf("")}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->if(uri!=null)perform{
        withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri)!!.use{it.write(exportDraft.toByteArray())}};notice="已导出"
    }}
    val importBackup=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)perform{
        restoreDraft=withContext(Dispatchers.IO){context.contentResolver.openInputStream(uri)!!.use{input->
            val data=readWordbookBytes(input,12*1024*1024);data.toString(Charsets.UTF_8)}}
        // Validate before asking for the final replacement confirmation.
        val preview=WordbookBackup.decode(restoreDraft!!)
        restoreInfo="将替换 ${preview.books.size} 本自建词书、${preview.edits.size} 本内置词表的修改、收藏、每日新词计划、选义／拼写／听写作答与当前选择。"
        confirm="restore"
    }}
    if(quiz){WordbookQuizScreen(container,modifier,quizMode){quiz=false};return}
    plan?.let{LessonScreen(container,modifier,initialPlan=it,onExit={plan=null});return}
    if(generating)WordbookLessonDialog(container,{generating=false}){plan=it;generating=false}
    Column(modifier.fillMaxSize().testTag("wordbook-screen")){
        TopAppBar(title={Text(if(selecting)"已选 ${selectedWords.size} 词"else "词书",maxLines=1)},navigationIcon={TextButton(enabled=!busy,onClick={if(selecting)finishSelection()else onClose()}){Text(if(selecting)"完成"else "返回")}},actions={Box{
            IconButton(enabled=!busy,onClick={menu=true}){Icon(Icons.Default.MoreVert,"词书管理")}
            DropdownMenu(menu,{menu=false}){
                fun close(){menu=false}
                if(selecting){
                    DropdownMenuItem(text={Text(if(shown.size>200)"选前 200 词"else "全选结果")},enabled=shown.isNotEmpty(),onClick={close();selectedWords=shown.take(200).map{it.word}},modifier=Modifier.testTag("book-select-all"))
                    DropdownMenuItem(text={Text("清空选择")},onClick={close();selectedWords=emptyList()},modifier=Modifier.testTag("book-select-clear"))
                    DropdownMenuItem(text={Text("收藏所选")},enabled=selectedWords.isNotEmpty(),onClick={close();val frozen=selectedWords.toSet();perform{repo.favoriteMany(frozen,true);finishSelection();notice="已收藏 ${frozen.size} 词"}},modifier=Modifier.testTag("book-select-favorite"))
                    DropdownMenuItem(text={Text("取消收藏所选")},enabled=selectedWords.isNotEmpty(),onClick={close();val frozen=selectedWords.toSet();perform{repo.favoriteMany(frozen,false);finishSelection();notice="已取消收藏 ${frozen.size} 词"}},modifier=Modifier.testTag("book-select-unfavorite"))
                    if(id!="personal")DropdownMenuItem(text={Text("移出当前词书")},enabled=selectedWords.isNotEmpty(),onClick={close();removeSelection=selectedWords.toList()},modifier=Modifier.testTag("book-select-remove"))
                }else{
                DropdownMenuItem(text={Text("批量管理")},enabled=state.ready && shown.isNotEmpty(),onClick={close();selecting=true;selectedWords=emptyList()},modifier=Modifier.testTag("book-select-mode"))
                DropdownMenuItem(text={Text("添加词")},enabled=state.ready,onClick={close();add=true},modifier=Modifier.testTag("book-add-word"))
                if(id!="personal")DropdownMenuItem(text={Text("批量加入学习")},enabled=state.ready,onClick={close();batch=true},modifier=Modifier.testTag("book-study-next"))
                DropdownMenuItem(text={Text("听写练习")},enabled=state.ready,onClick={close();quizMode=WordQuizMode.DICTATION;quiz=true},modifier=Modifier.testTag("book-dictation"))
                DropdownMenuItem(text={Text("拼写练习")},enabled=state.ready,onClick={close();quizMode=WordQuizMode.SPELLING;quiz=true},modifier=Modifier.testTag("book-spelling"))
                DropdownMenuItem(text={Text("选义练习")},enabled=state.ready,onClick={close();quizMode=WordQuizMode.MEANING;quiz=true},modifier=Modifier.testTag("book-quiz"))
                DropdownMenuItem(text={Text("生成口语课")},enabled=state.ready && entries.size>=5,onClick={close();generating=true},modifier=Modifier.testTag("book-open-course"))
                DropdownMenuItem(text={Text(if(hideMeanings)"显示全部释义"else "隐藏释义自测")},onClick={close();hideMeanings=!hideMeanings},modifier=Modifier.testTag("book-toggle-meanings"))
                DropdownMenuItem(text={Text(if(order==BookWordOrder.AZ)"改为字母倒序"else "改为字母正序")},onClick={close();order=if(order==BookWordOrder.AZ)BookWordOrder.ZA else BookWordOrder.AZ},modifier=Modifier.testTag("book-toggle-order"))
                DropdownMenuItem(text={Text("跳转字母")},enabled=shown.isNotEmpty(),onClick={close();letters=true},modifier=Modifier.testTag("book-jump-letters"))
                DropdownMenuItem(text={Text("词书说明")},onClick={close();information=true})
                DropdownMenuItem(text={Text("新建词书")},onClick={close();naming="create"},modifier=Modifier.testTag("book-create"))
                DropdownMenuItem(text={Text("粘贴词表")},onClick={close();paste=true})
                DropdownMenuItem(text={Text("导入 TXT 词表")},onClick={close();importText.launch(arrayOf("text/*","application/octet-stream"))})
                DropdownMenuItem(text={Text("导出当前词表")},enabled=state.ready,onClick={close();exportDraft=WordbookText.export(entries);export.launch("Eloise-$id.txt")})
                DropdownMenuItem(text={Text("备份全部词书")},enabled=state.ready,onClick={close();exportDraft=repo.export();export.launch("Eloise-wordbooks.json")})
                DropdownMenuItem(text={Text("恢复词书备份")},enabled=state.ready,onClick={close();importBackup.launch(arrayOf("application/json","text/*","application/octet-stream"))})
                if(id.startsWith("book_")){
                    DropdownMenuItem(text={Text("重命名词书")},onClick={close();naming="rename"})
                    DropdownMenuItem(text={Text("删除词书")},onClick={close();confirm="delete"},modifier=Modifier.testTag("book-delete"))
                }else if(id!="personal")DropdownMenuItem(text={Text("还原内置词表")},onClick={close();confirm="reset"})
                }
            }
        }})
        if(!state.ready){Text(state.issue ?: "正在读取词书…",Modifier.padding(16.dp));TextButton(onClick={scope.launch{repo.load()}}){Text("重试")}}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        browsingState.issue?.let{message->TextButton(onClick={scope.launch{container.wordbookBrowsing.flush()}}){Text("$message · 重试")}}
        notice?.let{Text(it,Modifier.padding(horizontal=16.dp).testTag("book-notice"),style=MaterialTheme.typography.bodySmall)}
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)){
        GlassPanel(Modifier.fillMaxSize(),radius=22,tint=MaterialTheme.colorScheme.surface.copy(alpha=.48f)){
        Column(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){
                        TextButton(enabled=state.ready && !busy,onClick={picker=true},modifier=Modifier.fillMaxWidth().testTag("wordbook-picker")){
                            Text("$name · ${entries.size} 词 ▾",style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurface)
                        }
                        DropdownMenu(picker,{picker=false},Modifier.heightIn(max=360.dp)){
                            repo.summaries(learning).forEach{book->DropdownMenuItem(text={Text("${book.name} · ${book.count}")},onClick={picker=false;perform{repo.select(book.id)}},modifier=Modifier.testTag("wordbook-choice-${book.id}"))}
                        }
                    }
                    TextButton(enabled=state.ready && !busy,onClick=onReview,modifier=Modifier.testTag("book-go-review")){Text("复习",style=MaterialTheme.typography.labelMedium)}
                }
                SecondaryTabRow(selectedTabIndex=filter.ordinal,containerColor=androidx.compose.ui.graphics.Color.Transparent,contentColor=MaterialTheme.colorScheme.onSurface,divider={}){
                    BookWordFilter.entries.forEach{choice->Tab(selected=filter==choice,onClick={filter=choice;order=if(choice==BookWordFilter.FAVORITE)BookWordOrder.FAVORITED else if(order==BookWordOrder.FAVORITED)BookWordOrder.AZ else order},modifier=Modifier.testTag("book-filter-${choice.name}")){Text(choice.label,Modifier.padding(horizontal=2.dp,vertical=12.dp),style=MaterialTheme.typography.labelMedium,maxLines=1,softWrap=false)}}
                }
                OutlinedTextField(search,{search=it.take(200)},singleLine=true,textStyle=MaterialTheme.typography.bodyMedium,placeholder={Text("搜索单词或释义",style=MaterialTheme.typography.bodyMedium)},modifier=Modifier.fillMaxWidth().testTag("book-search"))
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Text("${shown.size} 词",Modifier.weight(1f).testTag("book-result-count"),style=MaterialTheme.typography.labelSmall)
                    TextButton(onClick={order=when(order){BookWordOrder.AZ->BookWordOrder.ZA;BookWordOrder.ZA->if(filter==BookWordFilter.FAVORITE)BookWordOrder.FAVORITED else BookWordOrder.AZ;BookWordOrder.FAVORITED->BookWordOrder.AZ}},modifier=Modifier.testTag("book-order"),contentPadding=PaddingValues(horizontal=8.dp,vertical=0.dp)){Text(when(order){BookWordOrder.AZ->"A–Z ↓";BookWordOrder.ZA->"Z–A ↓";BookWordOrder.FAVORITED->"收藏时间 ↓"},style=MaterialTheme.typography.labelSmall)}
                    TextButton(onClick={hideMeanings=!hideMeanings},modifier=Modifier.testTag("book-meanings"),contentPadding=PaddingValues(horizontal=8.dp,vertical=0.dp)){Text(if(hideMeanings)"显示释义"else "隐藏释义",style=MaterialTheme.typography.labelSmall)}
                }
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.onSurface.copy(alpha=.12f))
            LazyColumn(state=list,modifier=Modifier.weight(1f).fillMaxWidth().testTag("wordbook-entries"),contentPadding=PaddingValues(bottom=12.dp)){
                itemsIndexed(shown,key={_,entry->entry.word}){index,entry->
                    Column(Modifier.fillMaxWidth()){
                        if(filter==BookWordFilter.FAVORITE && order==BookWordOrder.FAVORITED){
                            val date=WordbookBrowsing.favoriteDate(entry.word,state.data.favoriteTimes)
                            if(index==0 || date!=WordbookBrowsing.favoriteDate(shown[index-1].word,state.data.favoriteTimes))
                                Text(date,Modifier.padding(horizontal=16.dp,vertical=10.dp).testTag("book-favorite-date-$date"),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(Modifier.fillMaxWidth().padding(start=16.dp,end=4.dp,top=2.dp,bottom=2.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Box(Modifier.weight(.43f).padding(end=8.dp).testTag("book-row-${entry.word}").clickable(enabled=!busy){if(selecting)toggleWord(entry.word)else detailWord=entry.word}){
                                Text(entry.word,style=MaterialTheme.typography.titleSmall,maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)
                            }
                            val hidden=hideMeanings && entry.word !in revealed
                            Box(Modifier.weight(.57f).testTag(if(hidden)"book-reveal-${entry.word}"else "book-meaning-${entry.word}").clickable(enabled=!busy){
                                if(selecting)toggleWord(entry.word)else if(hidden)revealed=(revealed+entry.word).takeLast(200)else detailWord=entry.word
                            }){
                                Text(if(hidden)"点按看释义"else entry.meaning.ifBlank{"尚未填写释义"},style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            if(selecting)Checkbox(checked=entry.word in selectedWords,onCheckedChange={toggleWord(entry.word)},enabled=!busy,modifier=Modifier.testTag("book-select-${entry.word}").semantics{contentDescription="选择 ${entry.word}"})
                            else IconButton(enabled=!busy,onClick={perform{repo.favorite(entry.word,entry.word !in state.data.favorites)}},modifier=Modifier.testTag("book-favorite-${entry.word}")){
                                Icon(if(entry.word in state.data.favorites)Icons.Filled.Star else Icons.Outlined.StarBorder,if(entry.word in state.data.favorites)"取消收藏 ${entry.word}"else "收藏 ${entry.word}",tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(20.dp))
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal=16.dp),color=MaterialTheme.colorScheme.onSurface.copy(alpha=.10f))
                    }
                }
                item(key="end"){Text(if(shown.isEmpty())"没有匹配的单词"else "已到词表末尾 · ${shown.size} 词",Modifier.padding(16.dp).testTag("book-end"),style=MaterialTheme.typography.bodySmall)}
            }
        }
        }}
    }
    detailWord?.let{word->entries.firstOrNull{it.word==word}?.let{entry->
        WordbookWordDetails(container,entry,entry.word in studying,entry.word in state.data.favorites,busy,
            onFavorite={perform{repo.favorite(entry.word,entry.word !in state.data.favorites)}},
            onStudy={perform{container.learningRepository.addVocabularyTargets(listOf(entry));notice="已加入学习目标"}},
            onEdit={detailWord=null;edit=entry},onRemove=if(id=="personal")null else {{detailWord=null;removing=entry}},onDismiss={detailWord=null})
    }}
    removeSelection?.let{frozen->WordbookBatchRemoveDialog(name,frozen,busy,
        onDismiss={if(!busy)removeSelection=null},onConfirm={perform{repo.removeMany(id,frozen.toSet());removeSelection=null;finishSelection();notice="已从当前词书移出 ${frozen.size} 词"}})}
    removing?.let{entry->AlertDialog(onDismissRequest={removing=null},title={Text("移出 ${entry.word}？")},text={Text("仅移出当前词书，已有学习记录和其他词书保留。")},
        confirmButton={MessageActionButton(enabled=!busy,onClick={perform{repo.remove(id,entry.word);removing=null}},modifier=Modifier.testTag("book-remove-confirm")){Text("移出词表")}},dismissButton={TextButton(onClick={removing=null}){Text("取消")}})}
    if(letters)AlertDialog(onDismissRequest={letters=false},title={Text("跳转字母")},text={FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)){
        ('A'..'Z').forEach{letter->val index=WordbookBrowsing.letterIndex(shown,letter)
            TextButton(enabled=index>=0,onClick={letters=false;keyboard?.hide();scope.launch{withFrameNanos{};list.scrollToItem(index)}},modifier=Modifier.testTag("book-letter-$letter")){Text(letter.toString())}
        }
    }},confirmButton={TextButton(onClick={letters=false}){Text("关闭")}})
    if(information)AlertDialog(onDismissRequest={information=false},title={Text("词书说明")},text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("词汇范围独立于 A1–C2 口语难度。学习中表示已加入学习目标，不代表掌握。收藏与复习记录分别保存。收藏可按日期查看；旧记录没有日期时标为日期未知。批量管理每次最多 200 词，切换搜索、筛选或排序会清空选择。")
        if(id!="personal" && !id.startsWith("book_"))Text("ECDICT 参考词表 · 非官方考纲。可自行增删或纠正释义。")
    }},confirmButton={TextButton(onClick={information=false}){Text("关闭")}})
    if(batch){val targets=WordbookBrowsing.newTargets(entries,learning,batchCount)
        AlertDialog(onDismissRequest={batch=false},title={Text("加入学习")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("跳过已加入的词。本次加入 ${targets.size} 词；口语等级与已有复习记录保留。")
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf(5,10,20,50).forEach{count->
                com.eloise.app.ui.theme.GlassFilterChip(batchCount==count,{batchCount=count},label={Text("$count 词")},modifier=Modifier.testTag("book-batch-$count"))
            }}
        }},confirmButton={MessageActionButton(enabled=!busy && targets.isNotEmpty(),onClick={perform{container.learningRepository.addVocabularyTargets(targets);batch=false;notice="已加入 ${targets.size} 个学习目标"}},modifier=Modifier.testTag("book-batch-confirm")){Text("加入学习")}},dismissButton={TextButton(onClick={batch=false}){Text("取消")}})
    }
    if(add || edit!=null){var word by remember(edit){mutableStateOf(edit?.word.orEmpty())};var meaning by remember(edit){mutableStateOf(edit?.meaning.orEmpty())}
        AlertDialog(onDismissRequest={add=false;edit=null},title={Text(if(edit==null)"添加词" else "编辑词条")},text={Column{
            OutlinedTextField(word,{word=it},singleLine=true,enabled=edit==null,label={Text("英文单词")},modifier=Modifier.testTag("book-word-input"))
            OutlinedTextField(meaning,{meaning=it.take(500)},label={Text("中文释义（可选）")},modifier=Modifier.testTag("book-meaning-input"))
            notice?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }},confirmButton={MessageActionButton(enabled=!busy && word.isNotBlank(),onClick={perform{
            val entry=BookWord(word.trim().lowercase(Locale.ROOT),meaning.trim()).validated()
            if(id=="personal")container.learningRepository.saveWord(entry.word,entry.meaning,"","wordbook-manual")else repo.put(id,listOf(entry))
            add=false;edit=null
        }},modifier=Modifier.testTag("book-word-save")){Text("保存")}},dismissButton={TextButton(onClick={add=false;edit=null}){Text("取消")}})
    }
    naming?.let{mode->var nameDraft by remember(mode){mutableStateOf(if(mode=="rename")name else "")}
        AlertDialog(onDismissRequest={naming=null;pendingImport=null},title={Text(if(mode=="rename")"重命名词书"else"新建词书")},text={Column{
            OutlinedTextField(nameDraft,{nameDraft=it.take(60)},singleLine=true,label={Text("词书名称")},modifier=Modifier.testTag("book-name-input"))
            pendingImport?.let{Text("将导入 ${it.size} 个词，不会改变口语等级或学习记录。")};notice?.let{Text(it)}
        }},confirmButton={MessageActionButton(enabled=!busy && nameDraft.isNotBlank(),onClick={perform{
            if(mode=="rename")repo.rename(id,nameDraft)else repo.create(nameDraft,pendingImport.orEmpty());naming=null;pendingImport=null
        }},modifier=Modifier.testTag("book-name-save")){Text("保存")}},dismissButton={TextButton(onClick={naming=null;pendingImport=null}){Text("取消")}})
    }
    if(paste){var text by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={paste=false},title={Text("粘贴词表")},text={Column{
            Text("每行一个英文单词，可用 Tab 分隔中文释义。会先预览数量，再创建新词书。")
            OutlinedTextField(text,{text=it.take(100000)},modifier=Modifier.heightIn(max=240.dp).testTag("book-paste-input"));notice?.let{Text(it)}
        }},confirmButton={MessageActionButton(enabled=!busy,onClick={perform{pendingImport=WordbookText.parse(text);paste=false;naming="import"}}){Text("预览导入")}},dismissButton={TextButton(onClick={paste=false}){Text("取消")}})
    }
    confirm?.let{action->AlertDialog(onDismissRequest={confirm=null;restoreDraft=null},title={Text(when(action){"delete"->"删除词书？";"reset"->"还原内置词表？";else->"替换全部词书资料？"})},text={Text((if(action=="restore")"$restoreInfo\n"else "")+"此操作修改词书及对应练习安排；已有 FSRS 复习、开口证据和口语难度保留。")},
        confirmButton={MessageActionButton(enabled=!busy,onClick={perform{when(action){"delete"->repo.delete(id);"reset"->repo.reset(id);else->repo.restore(checkNotNull(restoreDraft))};confirm=null;restoreDraft=null}},modifier=Modifier.testTag("book-confirm")){Text("确认")}},dismissButton={TextButton(onClick={confirm=null;restoreDraft=null}){Text("取消")}})}
}

private fun readWordbookBytes(input:java.io.InputStream,max:Int):ByteArray {
    val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
    while(true){val count=input.read(buffer);if(count<0)break;require(out.size()+count<=max){"文件超过允许大小"};out.write(buffer,0,count)}
    return out.toByteArray()
}
