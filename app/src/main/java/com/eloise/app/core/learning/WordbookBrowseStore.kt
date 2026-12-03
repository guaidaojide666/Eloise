package com.eloise.app.core.learning

import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable data class BookBrowsePosition(
    val query:String="",val filter:BookWordFilter=BookWordFilter.ALL,val order:BookWordOrder=BookWordOrder.AZ,
    val hideMeanings:Boolean=false,val anchor:String?=null,val index:Int=0,val offset:Int=0
) {
    fun validated()=apply {
        require(query.length<=200 && index in 0..20000 && offset in 0..10000)
        anchor?.let{BookWord(it).validated()}
    }
    fun indexIn(entries:List<BookWord>):Int = anchor?.let{word->entries.indexOfFirst{it.word==word}}?.takeIf{it>=0}
        ?: index.coerceIn(0,entries.lastIndex.coerceAtLeast(0))
}
@Serializable data class BookBrowseData(val version:Int=1,val books:Map<String,BookBrowsePosition> = emptyMap()) {
    fun validated()=apply {
        require(version==1 && books.size<=26 && books.keys.all{it in WordbookCatalog.ids || runCatching{VocabularyBook(it,"x",emptyList()).validated()}.isSuccess})
        books.values.forEach{it.validated()}
    }
}
data class BookBrowseLoaded(val loaded:Boolean=false,val data:BookBrowseData=BookBrowseData(),val issue:String?=null)

/** Small, private navigation preferences; never rewrites the large dictionary on every scroll. */
class WordbookBrowseStore(private val directory:File,private val io:CoroutineDispatcher=Dispatchers.IO) {
    private val mutex=Mutex();private val scope=CoroutineScope(SupervisorJob()+io)
    private val _state=MutableStateFlow(BookBrowseLoaded());val state=_state.asStateFlow()
    private val file get()=File(directory,"browsing.json")
    suspend fun load()=withContext(io){mutex.withLock{
        if(_state.value.loaded)return@withLock
        try {
            val data=if(!file.exists())BookBrowseData()else {
                require(file.length()<=128*1024)
                EloiseJson.instance.decodeFromString<BookBrowseData>(file.readText(Charsets.UTF_8)).validated()
            }
            _state.value=BookBrowseLoaded(true,data)
        }catch(c:CancellationException){throw c}catch(_:Exception){
            _state.value=BookBrowseLoaded(issue="浏览位置无法读取，原文件已保留")
        }
    }}
    fun get(id:String)=_state.value.data.books[id] ?: BookBrowsePosition()
    @Synchronized fun update(id:String,position:BookBrowsePosition) {
        if(!_state.value.loaded)return
        val previous=_state.value.data.books
        if(previous[id]==position)return
        // Keep at most the catalogue plus twenty custom books, dropping deleted books' oldest entries.
        val books=(previous-id).toMutableMap().apply{put(id,position.validated())}.entries.toList().takeLast(26).associate{it.toPair()}
        _state.value=_state.value.copy(data=BookBrowseData(books=books).validated(),issue=null)
        scope.launch {flush()}
    }
    suspend fun flush()=withContext(io){mutex.withLock{
        if(!_state.value.loaded)return@withLock
        val data=_state.value.data
        try {
            check(directory.isDirectory || directory.mkdirs())
            val temp=File.createTempFile("browse-",".tmp",directory)
            try {
                val bytes=EloiseJson.instance.encodeToString(data).toByteArray(Charsets.UTF_8);require(bytes.size<=128*1024)
                FileOutputStream(temp).use{it.write(bytes);it.fd.sync()}
                Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
            }finally{temp.delete()}
        }catch(c:CancellationException){throw c}catch(_:Exception){_state.value=_state.value.copy(issue="浏览位置暂未保存，请重试")}
    }}
}
