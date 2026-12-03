package com.eloise.app.core.learning

import java.util.Locale
import java.util.UUID
import kotlin.random.Random

/** Compare a word form, without silently correcting a typo or accepting a different word. */
object SpellingRules {
    fun normalized(value:String)=value.trim().lowercase(Locale.ROOT)
        .replace('’','\'').replace('‘','\'').replace('ʼ','\'')
        .replace('‐','-').replace('‑','-').replace('–','-').replace('—','-')
    private val tokens=Regex("[a-z]+(?:['-][a-z]+)*")
    fun revealsWord(meaning:String,word:String)=tokens.findAll(normalized(meaning)).any{it.value==normalized(word)}
    fun matches(word:String,input:String)=normalized(word)==normalized(input)
    fun hint(word:String):String=word.mapIndexed{index,char->if(!char.isLetter() || (index==0 && letters(word)>1))char.toString()else "_"}.joinToString(" ")
    fun letters(word:String)=word.count{it.isLetter()}
}

object SpellingQuizFactory {
    fun create(bookId:String,name:String,entries:List<BookWord>,count:Int,now:Long,
        onlyWords:Set<String>?=null,id:String=UUID.randomUUID().toString()):MeaningQuiz {
        require(count in listOf(5,10))
        val questions=entries.distinctBy{it.word}.filter{it.meaning.isNotBlank() && MeaningQuizFactory.normalized(it.meaning).isNotEmpty() && !SpellingRules.revealsWord(it.meaning,it.word) && (onlyWords==null || it.word in onlyWords)}
            .onEach{it.validated()}.shuffled(Random(id.hashCode())).take(count)
            .map{MeaningQuestion(it.word,listOf(it.meaning),0).validated(WordQuizMode.SPELLING)}
        require(questions.isNotEmpty()){"没有可用于拼写的释义，请补充释义或选择其他词书"}
        return MeaningQuiz(id,bookId,name,now,questions,mode=WordQuizMode.SPELLING).validated()
    }
}


object DictationQuizFactory {
    fun create(bookId:String,name:String,entries:List<BookWord>,count:Int,now:Long,
        onlyWords:Set<String>?=null,id:String=UUID.randomUUID().toString()):MeaningQuiz {
        require(count in listOf(5,10))
        val questions=entries.distinctBy{it.word}.filter{onlyWords==null || it.word in onlyWords}.onEach{it.validated()}
            .shuffled(Random(id.hashCode())).take(count).map{MeaningQuestion(it.word,listOf(it.meaning),0).validated(WordQuizMode.DICTATION)}
        require(questions.isNotEmpty()){"这本词书还没有可听写的单词"}
        return MeaningQuiz(id,bookId,name,now,questions,mode=WordQuizMode.DICTATION).validated()
    }
}
