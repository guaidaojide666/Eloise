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
    @EncodeDefault(EncodeDefault.Mode.NEVER) val favorites:Set<String> = emptySet()) {
    fun validated()=apply {
        require(format=="eloise.wordbooks" && version==1 && books.size<=20 && books.map{it.id}.distinct().size==books.size)
        books.forEach{it.validated()};require(selectedId in WordbookCatalog.ids+books.map{it.id})
        require(edits.keys.all{it in WordbookCatalog.ids-"personal"})
        edits.values.forEach{validateWords(it.additions);require(it.excluded.size<=20000 && it.excluded.all{w->EnglishLemmatizer.WORD.matches(w) && w.length<=60})}
        require(books.sumOf{it.words.size}+edits.values.sumOf{it.additions.size+it.excluded.size}<=60000)
        require(favorites.size<=20000 && favorites.all{it.length in 1..60 && it==it.lowercase(Locale.ROOT) && EnglishLemmatizer.WORD.matches(it)})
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
            java.io.FileOutputStream(temp).use{out->out.write(EloiseJson.instance.encodeToString(next).toByteArray(Charsets.UTF_8));out.fd.sync()}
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
    suspend fun delete(id:String)=change{data->check(data.books.any{it.id==id}){"内置词书不能删除，可切换其他词书"};data.copy(selectedId=if(data.selectedId==id)"personal"else data.selectedId,books=data.books.filterNot{it.id==id})}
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
    suspend fun favorite(word:String,selected:Boolean)=change{data->
        BookWord(word).validated();data.copy(favorites=if(selected)data.favorites+word else data.favorites-word)
    }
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
