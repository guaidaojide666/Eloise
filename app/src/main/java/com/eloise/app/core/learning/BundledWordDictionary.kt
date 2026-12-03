package com.eloise.app.core.learning

import com.eloise.app.core.serialization.EloiseJson
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable data class DictionaryEntry(val word:String,val phonetic:String="",val senses:List<String> = emptyList(),val forms:Map<String,String> = emptyMap()){
    fun validated()=apply{
        BookWord(word).validated()
        require(phonetic.length<=120 && senses.size<=64 && senses.sumOf{it.length}<=6000 && senses.all{it.isNotBlank() && it.length<=3000})
        require(forms.keys.all{it in DictionarySource.formLabels} && forms.values.all{it.isNotBlank() && it.length<=120})
        require((listOf(phonetic)+senses+forms.values).all{value->value.none{it.isISOControl()}})
    }
}

object DictionarySource {
    const val revision="39cfb9672c0906b63569e0453c2e6abfb9ab182a"
    const val url="https://github.com/skywind3000/ECDICT/tree/$revision"
    val formLabels=linkedMapOf("p" to "过去式","d" to "过去分词","i" to "现在分词","3" to "第三人称单数","r" to "比较级","t" to "最高级","s" to "复数","0" to "原形")
}

/** Read-only reference: load one letter on IO, retain at most two letters, never write learning data. */
class BundledWordDictionary(private val readAsset:(String)->String,private val io:CoroutineDispatcher=Dispatchers.IO){
    private val mutex=Mutex()
    private val cache=linkedMapOf<Char,Map<String,DictionaryEntry>>()
    suspend fun license():String=withContext(io){
        try{readAsset("licenses/ecdict/LICENSE.txt").also{require(it.length<=8000)}}
        catch(c:CancellationException){throw c}
        catch(_:Exception){"许可暂不可用，请查看项目内 ECDICT LICENSE。"}
    }
    suspend fun lookup(word:String):DictionaryEntry?=withContext(io){
        BookWord(word).validated()
        mutex.withLock{
            val letter=word.first()
            val entries=cache.remove(letter) ?: run{
                val raw=readAsset("dictionary/$letter.json")
                require(raw.toByteArray(Charsets.UTF_8).size<=2*1024*1024)
                val list=EloiseJson.instance.decodeFromString<List<DictionaryEntry>>(raw)
                require(list.size<=3000 && list.map{it.word}.distinct().size==list.size)
                list.forEach{it.validated();require(it.word.first()==letter)}
                currentCoroutineContext().ensureActive()
                list.associateBy{it.word}
            }
            cache[letter]=entries
            while(cache.size>2)cache.remove(cache.keys.first())
            entries[word]
        }
    }
}
