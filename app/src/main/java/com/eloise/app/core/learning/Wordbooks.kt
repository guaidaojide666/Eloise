package com.eloise.app.core.learning

import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.VocabularyWordEntity
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*

@Serializable data class BookWord(val word:String,val meaning:String="") {
    fun validated()=apply{require(word==word.lowercase(Locale.ROOT) && word.length in 1..60 && EnglishLemmatizer.WORD.matches(word));require(meaning.length<=500)}
    fun target()=VocabularyWordEntity(word,word,"",meaning)
}
@Serializable data class VocabularyBook(val id:String,val name:String,val words:List<BookWord>) {
    fun validated()=apply{require(id.startsWith("book_") && UUID.fromString(id.removePrefix("book_")).toString()==id.removePrefix("book_"));require(name.isNotBlank() && name.length<=60);validateWords(words)}
}
@Serializable data class BookEdits(val additions:List<BookWord> = emptyList(),val excluded:Set<String> = emptySet())
@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class WordbookData(val version:Int=1,val selectedId:String="personal",val books:List<VocabularyBook> = emptyList(),val edits:Map<String,BookEdits> = emptyMap(),val format:String="eloise.wordbooks",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val favorites:Set<String> = emptySet(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val daily:Map<String,WordbookDaily> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val practice:WordbookPractice=WordbookPractice(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val favoriteTimes:Map<String,Long> = emptyMap()) {
    fun validated()=apply {
        require(format=="eloise.wordbooks" && version==1 && books.size<=20 && books.map{it.id}.distinct().size==books.size)
        books.forEach{it.validated()};require(selectedId in WordbookCatalog.ids+books.map{it.id})
        require(daily.keys.all{it in (WordbookCatalog.ids-"personal")+books.map{it.id}});daily.values.forEach{it.validated()}
        practice.validated((WordbookCatalog.ids+books.map{it.id}).toSet())
        require(edits.keys.all{it in WordbookCatalog.ids-"personal"})
        edits.values.forEach{validateWords(it.additions);require(it.excluded.size<=20000 && it.excluded.all{w->EnglishLemmatizer.WORD.matches(w) && w.length<=60})}
        require(books.sumOf{it.words.size}+edits.values.sumOf{it.additions.size+it.excluded.size}<=60000)
        require(favorites.size<=20000 && favorites.all{it.length in 1..60 && it==it.lowercase(Locale.ROOT) && EnglishLemmatizer.WORD.matches(it)})
        require(favoriteTimes.keys.all{it in favorites} && favoriteTimes.values.all{it in 0..253402300799999L})
    }
}
private fun validateWords(words:List<BookWord>){require(words.size<=20000 && words.map{it.word}.distinct().size==words.size);words.forEach{it.validated()}}
data class BookSummary(val id:String,val name:String,val count:Int,val custom:Boolean=false)
data class WordbookLoaded(val ready:Boolean=false,val data:WordbookData=WordbookData(),val issue:String?=null)

object WordbookCatalog {
    val names=linkedMapOf("personal" to "我的生词本","cet4" to "四级词汇","cet6" to "六级词汇","ielts" to "雅思词汇","toefl" to "托福词汇","graduate" to "考研词汇")
    val ids get()=names.keys
}

/** Book membership is independent of Room evidence, FSRS and speaking level. */
class WordbookRepository(private val directory:File,private val readAsset:(String)->String,
    private val io:CoroutineDispatcher=Dispatchers.IO) {
    private val mutex=Mutex();private val catalog=mutableMapOf<String,List<BookWord>>()
    private val _state=MutableStateFlow(WordbookLoaded());val state=_state.asStateFlow()
    private val file get()=File(directory,"wordbooks.json")
    suspend fun load()=withContext(io){mutex.withLock{
        if(_state.value.ready)return@withLock
        try {
            val data=if(!file.exists())WordbookData()else{require(file.length()<=12*1024*1024);EloiseJson.instance.decodeFromString<WordbookData>(file.readText()).validated()}
            for(id in WordbookCatalog.ids-"personal")if(id !in catalog){
                val entries=EloiseJson.instance.decodeFromString<List<BookWord>>(readAsset("wordbooks/$id.json"));validateWords(entries);require(entries.size>=1000);catalog[id]=entries
            }
            _state.value=WordbookLoaded(true,data)
        }catch(c:CancellationException){throw c}catch(_:Exception){_state.value=WordbookLoaded(issue="词书无法读取，原资料已保留。请重试。")}
    }}
    private suspend fun change(transform:(WordbookData)->WordbookData)=withContext(io){mutex.withLock{
        check(_state.value.ready){"词书尚未就绪，请先重试读取"}
        val next=transform(_state.value.data).validated();check(directory.isDirectory || directory.mkdirs())
        val temp=File.createTempFile("wordbooks-",".tmp",directory)
        try {
            java.io.FileOutputStream(temp).use{out->val bytes=EloiseJson.instance.encodeToString(next).toByteArray(Charsets.UTF_8);require(bytes.size<=12*1024*1024){"词书资料超过 12 MB"};out.write(bytes);out.fd.sync()}
            currentCoroutineContext().ensureActive()
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            _state.value=WordbookLoaded(true,next)
        }finally{temp.delete()}
    }}
    fun entries(id:String,personal:List<VocabularyWordEntity> = emptyList()):List<BookWord> {
        val data=_state.value.data
        if(id=="personal")return personal.map{BookWord(it.wordLower,it.chineseMeaning.take(500))}.distinctBy{it.word}
        data.books.firstOrNull{it.id==id}?.let{return it.words}
        val edit=data.edits[id] ?: BookEdits();val extra=edit.additions.associateBy{it.word}
        return (catalog[id].orEmpty().filter{it.word !in edit.excluded && it.word !in extra}+edit.additions).sortedBy{it.word}
    }
    fun summaries(personal:List<VocabularyWordEntity> = emptyList())=
        WordbookCatalog.names.map{(id,name)->BookSummary(id,name,entries(id,personal).size)}+
            _state.value.data.books.map{BookSummary(it.id,it.name,it.words.size,true)}
    fun selected(personal:List<VocabularyWordEntity> = emptyList())=entries(_state.value.data.selectedId,personal)
    fun selectedName()=WordbookCatalog.names[_state.value.data.selectedId] ?: _state.value.data.books.firstOrNull{it.id==_state.value.data.selectedId}?.name ?: "我的生词本"
    suspend fun select(id:String)=change{it.copy(selectedId=id)}
    suspend fun create(name:String,words:List<BookWord> = emptyList()):String {
        val id="book_${UUID.randomUUID()}";change{it.copy(selectedId=id,books=it.books+VocabularyBook(id,name.trim(),words))};return id
    }
    suspend fun rename(id:String,name:String)=change{data->check(data.books.any{it.id==id}){"只能重命名自建词书"};data.copy(books=data.books.map{if(it.id==id)it.copy(name=name.trim())else it})}
    suspend fun delete(id:String)=change{data->
        check(data.books.any{it.id==id}){"内置词书不能删除，可切换其他词书"}
        val old=listOfNotNull(data.practice.current[id],data.practice.spelling[id],data.practice.dictation[id]).filter{it.answers.isNotEmpty()}.sortedByDescending{it.startedAt}
        val history=(old+data.practice.history).take(20)
        data.copy(selectedId=if(data.selectedId==id)"personal"else data.selectedId,books=data.books.filterNot{it.id==id},daily=data.daily-id,
            practice=data.practice.copy(current=data.practice.current-id,spelling=data.practice.spelling-id,dictation=data.practice.dictation-id,history=history))
    }
    suspend fun put(id:String,words:List<BookWord>)=change{data->
        validateWords(words);require(id!="personal"){"请在生词本中编辑个人学习卡"}
        if(id in WordbookCatalog.ids){val old=data.edits[id] ?: BookEdits();val added=(old.additions.filterNot{w->words.any{it.word==w.word}}+words)
            data.copy(edits=data.edits+(id to old.copy(additions=added,excluded=old.excluded-words.map{it.word}.toSet())))
        }else{check(data.books.any{it.id==id});data.copy(books=data.books.map{if(it.id==id)it.copy(words=it.words.filterNot{w->words.any{it.word==w.word}}+words)else it})}
    }
    suspend fun remove(id:String,word:String)=change{data->
        require(id!="personal")
        if(id in WordbookCatalog.ids){val old=data.edits[id] ?: BookEdits();data.copy(edits=data.edits+(id to old.copy(additions=old.additions.filterNot{it.word==word},excluded=old.excluded+word)))}
        else{check(data.books.any{it.id==id});data.copy(books=data.books.map{if(it.id==id)it.copy(words=it.words.filterNot{it.word==word})else it})}
    }
    suspend fun reset(id:String)=change{data->require(id in WordbookCatalog.ids-"personal");data.copy(edits=data.edits-id)}
    suspend fun favorite(word:String,selected:Boolean,now:Long=System.currentTimeMillis())=favoriteMany(setOf(word),selected,now)
    suspend fun favoriteMany(words:Set<String>,selected:Boolean,now:Long=System.currentTimeMillis())=change{data->
        require(words.size in 1..200 && now in 0..253402300799999L);words.forEach{BookWord(it).validated()}
        // Repeated selection preserves the original date, including unknown dates in old backups.
        val times=if(selected)data.favoriteTimes+(words-data.favorites).associateWith{now} else data.favoriteTimes-words
        data.copy(favorites=if(selected)data.favorites+words else data.favorites-words,favoriteTimes=times)
    }
    suspend fun removeMany(id:String,words:Set<String>)=change{data->
        require(id!="personal"){"个人学习卡不能在词书里批量移除"}
        require(words.size in 1..200);words.forEach{BookWord(it).validated()}
        check(id in WordbookCatalog.ids || data.books.any{it.id==id}){"词书已被移除"}
        check(entries(id).map{it.word}.toSet().containsAll(words)){"所选词条已变化，请重新选择"}
        if(id in WordbookCatalog.ids){
            val old=data.edits[id] ?: BookEdits()
            data.copy(edits=data.edits+(id to old.copy(additions=old.additions.filterNot{it.word in words},excluded=old.excluded+words)))
        }else data.copy(books=data.books.map{if(it.id==id)it.copy(words=it.words.filterNot{it.word in words})else it})
    }
    suspend fun setDailyQuota(id:String,quota:Int)=change{data->
        data.copy(daily=data.daily+(id to (data.daily[id] ?: WordbookDaily()).copy(quota=quota)))
    }
    /** Same-day generation is idempotent. A previous day's unfinished plan needs an explicit replacement. */
    suspend fun startDaily(id:String,cards:List<VocabularyWordEntity>,now:Long,date:java.time.LocalDate,replacePrevious:Boolean=false)=change{data->
        require(id!="personal" && id in WordbookCatalog.ids+data.books.map{it.id})
        val config=data.daily[id] ?: WordbookDaily()
        if(config.plan?.date==date.toString())data else {
            check(config.plan==null || replacePrevious){"请先确认是否结束上一次新词计划"}
            data.copy(daily=data.daily+(id to config.copy(plan=WordbookDaily.create(config.quota,entries(id),cards,now,date))))
        }
    }
    suspend fun startQuiz(id:String,personal:List<VocabularyWordEntity>,count:Int,now:Long,replace:Boolean=false,onlyWords:Set<String>?=null,mode:WordQuizMode=WordQuizMode.MEANING)=change{data->
        require(id in WordbookCatalog.ids+data.books.map{it.id})
        val old=data.practice.run(id,mode)
        check(old==null || old.complete || replace){"上次练习尚未结束，请先继续或确认换一组"}
        val name=WordbookCatalog.names[id] ?: data.books.single{it.id==id}.name
        val run=when(mode){
            WordQuizMode.MEANING->MeaningQuizFactory.create(id,name,entries(id,personal),count,now,onlyWords)
            WordQuizMode.SPELLING->SpellingQuizFactory.create(id,name,entries(id,personal),count,now,onlyWords)
            WordQuizMode.DICTATION->DictationQuizFactory.create(id,name,entries(id,personal),count,now,onlyWords)
        }
        val history=(if(old!=null && old.answers.isNotEmpty())listOf(old)+data.practice.history else data.practice.history).take(20)
        data.copy(practice=data.practice.copy(history=history).withRun(id,run))
    }
    private suspend fun changeQuiz(id:String,runId:String,mode:WordQuizMode,transform:(MeaningQuiz)->MeaningQuiz)=change{data->
        val old=checkNotNull(data.practice.run(id,mode)){"练习已被移除"};check(old.id==runId){"练习已更换，请重新查看"}
        data.copy(practice=data.practice.withRun(id,transform(old).validated()))
    }
    suspend fun answerQuiz(id:String,runId:String,revision:Int,index:Int,choice:Int,now:Long)=changeQuiz(id,runId,WordQuizMode.MEANING){it.answer(revision,index,choice,now)}
    suspend fun answerSpelling(id:String,runId:String,revision:Int,index:Int,text:String,now:Long)=changeQuiz(id,runId,WordQuizMode.SPELLING){it.spell(revision,index,text,now)}
    suspend fun noteDictationPlayback(id:String,runId:String,revision:Int,index:Int)=change{data->
        val old=data.practice.dictation[id]
        if(old?.id!=runId)data else data.copy(practice=data.practice.withRun(id,old.notePlayback(revision,index)))
    }
    suspend fun answerDictation(id:String,runId:String,revision:Int,index:Int,text:String,now:Long)=changeQuiz(id,runId,WordQuizMode.DICTATION){it.spell(revision,index,text,now)}
    suspend fun nextQuiz(id:String,runId:String,revision:Int,mode:WordQuizMode=WordQuizMode.MEANING)=changeQuiz(id,runId,mode){it.next(revision)}
    suspend fun undoQuiz(id:String,runId:String,revision:Int,mode:WordQuizMode=WordQuizMode.MEANING)=changeQuiz(id,runId,mode){it.undo(revision)}
    suspend fun restore(json:String)=change{WordbookBackup.decode(json)}
    fun export()=EloiseJson.instance.encodeToString(_state.value.data.also{check(_state.value.ready)})
}

object WordbookBackup {
    fun decode(json:String):WordbookData {
        require(json.toByteArray().size<=12*1024*1024){"备份最多 12 MB"}
        require(EloiseJson.instance.parseToJsonElement(json).jsonObject["format"]?.jsonPrimitive?.content=="eloise.wordbooks"){"请选择 Eloise 词书备份"}
        return EloiseJson.instance.decodeFromString<WordbookData>(json).validated()
    }
}

object WordbookText {
    fun parse(text:String):List<BookWord> {
        require(text.toByteArray().size<=2*1024*1024){"词表最多 2 MB"}
        val result=linkedMapOf<String,BookWord>()
        text.removePrefix("\uFEFF").lineSequence().filter{it.isNotBlank()}.forEachIndexed{index,line->
            val pair=line.split('\t',limit=2);val word=pair[0].trim().lowercase(Locale.ROOT)
            require(EnglishLemmatizer.WORD.matches(word) && word.length<=60){"第 ${index+1} 行不是单个英文单词，请使用每行一词，释义以 Tab 分隔"}
            val item=BookWord(word,pair.getOrElse(1){""}.trim()).validated();result[word]=item
            require(result.size<=20000){"每本最多 20000 个词"}
        }
        require(result.isNotEmpty()){"请先填入单词"};return result.values.toList()
    }
    fun export(words:List<BookWord>)=words.joinToString("\n"){it.word+if(it.meaning.isNotBlank())"\t"+it.meaning.replace(Regex("[\r\n\t]+")," ")else ""}
}

object WordbookCourseSelection {
    fun pick(entries:List<BookWord>,learning:List<VocabularyWordEntity>,now:Long,offset:Int=0):List<BookWord> {
        val cards=learning.associateBy{it.wordLower}
        val ordered=entries.distinctBy{it.word}.sortedWith(compareBy<BookWord>{
            val card=cards[it.word];when{card!=null && card.nextReviewEpochMs<=now->0;card==null->1;else->2}
        }.thenBy{cards[it.word]?.nextReviewEpochMs ?: Long.MAX_VALUE}.thenBy{it.word})
        if(ordered.size<5)return ordered
        val start=offset.mod(ordered.size)
        return (ordered.drop(start)+ordered.take(start)).take(6)
    }
}
