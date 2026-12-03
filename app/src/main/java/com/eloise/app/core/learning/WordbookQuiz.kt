@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.eloise.app.core.learning

import java.util.Locale
import java.util.UUID
import kotlin.random.Random
import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault

@Serializable enum class WordQuizMode(val label:String) { MEANING("选义练习"), SPELLING("拼写练习"), DICTATION("听写练习") }

@Serializable data class MeaningQuestion(val word:String,val choices:List<String>,val correct:Int) {
    fun validated(mode:WordQuizMode=WordQuizMode.MEANING)=apply {
        require(choices.size==(if(mode==WordQuizMode.MEANING)4 else 1) && correct in choices.indices)
        choices.forEach{require((mode==WordQuizMode.DICTATION || it.isNotBlank()) && it.length<=500)}
        require(choices.map(MeaningQuizFactory::normalized).distinct().size==choices.size)
        BookWord(word,choices[correct]).validated()
    }
}
@Serializable data class MeaningAnswer(val choice:Int,val at:Long,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val typed:String?=null) {
    fun validated(mode:WordQuizMode=WordQuizMode.MEANING)=apply{
        require(at>=0)
        if(mode==WordQuizMode.MEANING)require(choice in 0..3 && typed==null)
        else require(choice==0 && typed!=null && typed.isNotBlank() && typed.length<=80)
    }
}
@Serializable data class MeaningQuiz(
    val id:String,val bookId:String,val bookName:String,val startedAt:Long,val questions:List<MeaningQuestion>,
    val answers:List<MeaningAnswer> = emptyList(),val awaitingNext:Boolean=false,val revision:Int=0,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val mode:WordQuizMode=WordQuizMode.MEANING,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val played:Set<Int> = emptySet()
) {
    val complete get()=answers.size==questions.size && !awaitingNext
    fun correctAt(index:Int)=if(mode==WordQuizMode.MEANING)answers[index].choice==questions[index].correct
        else SpellingRules.matches(questions[index].word,checkNotNull(answers[index].typed))
    val correctCount get()=answers.indices.count{correctAt(it)}
    val wrongWords get()=answers.indices.filterNot{correctAt(it)}.map{questions[it].word}
    fun validated()=apply {
        require(UUID.fromString(id).toString()==id && validQuizBook(bookId))
        require(bookName.isNotBlank() && bookName.length<=60 && startedAt>=0 && revision>=0)
        require(questions.size in 1..10 && questions.map{it.word}.distinct().size==questions.size)
        questions.forEach{it.validated(mode)};require(answers.size<=questions.size);answers.forEach{it.validated(mode)}
        require(!awaitingNext || answers.isNotEmpty())
        require(played.all{it in questions.indices} && (mode==WordQuizMode.DICTATION || played.isEmpty()))
        if(mode==WordQuizMode.DICTATION)require(answers.indices.all{it in played})
    }
    fun answer(expectedRevision:Int,index:Int,choice:Int,at:Long):MeaningQuiz {
        check(mode==WordQuizMode.MEANING)
        return commit(expectedRevision,index,MeaningAnswer(choice,at))
    }
    fun spell(expectedRevision:Int,index:Int,text:String,at:Long):MeaningQuiz {
        check(mode!=WordQuizMode.MEANING)
        return commit(expectedRevision,index,MeaningAnswer(0,at,text))
    }
    private fun commit(expectedRevision:Int,index:Int,answer:MeaningAnswer):MeaningQuiz {
        answer.validated(mode)
        check(mode!=WordQuizMode.DICTATION || index in played){"请先播放本题音频"}
        // Retries are idempotent; undo/next invalidate stale submissions.
        if(revision==expectedRevision+1 && awaitingNext && answers.lastIndex==index &&
            answers.last().choice==answer.choice && answers.last().typed==answer.typed)return this
        check(revision==expectedRevision && !awaitingNext && index==answers.size && index<questions.size){"题目已更新，请重新查看"}
        return copy(answers=answers+answer,awaitingNext=true,revision=Math.addExact(revision,1)).validated()
    }
    fun notePlayback(expectedRevision:Int,index:Int):MeaningQuiz {
        check(mode==WordQuizMode.DICTATION)
        if(revision!=expectedRevision || awaitingNext || index!=answers.size || index !in questions.indices)return this
        return copy(played=played+index).validated()
    }
    fun next(expectedRevision:Int):MeaningQuiz {
        check(revision==expectedRevision && awaitingNext){"题目已更新，请重新查看"}
        return copy(awaitingNext=false,revision=Math.addExact(revision,1))
    }
    fun undo(expectedRevision:Int):MeaningQuiz {
        check(revision==expectedRevision && answers.isNotEmpty()){"没有可撤回的作答"}
        return copy(answers=answers.dropLast(1),awaitingNext=false,revision=Math.addExact(revision,1))
    }
}
private fun validQuizBook(id:String)=id in WordbookCatalog.ids || runCatching{VocabularyBook(id,"x",emptyList()).validated()}.isSuccess

@Serializable data class WordbookPractice(val current:Map<String,MeaningQuiz> = emptyMap(),val history:List<MeaningQuiz> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val spelling:Map<String,MeaningQuiz> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val dictation:Map<String,MeaningQuiz> = emptyMap()) {
    fun validated(bookIds:Set<String>)=apply {
        require(current.size<=26 && spelling.size<=26 && dictation.size<=26 && (current.keys+spelling.keys+dictation.keys).all{it in bookIds} && history.size<=20)
        current.forEach{(id,run)->run.validated();require(run.bookId==id && run.mode==WordQuizMode.MEANING)}
        spelling.forEach{(id,run)->run.validated();require(run.bookId==id && run.mode==WordQuizMode.SPELLING)}
        dictation.forEach{(id,run)->run.validated();require(run.bookId==id && run.mode==WordQuizMode.DICTATION)}
        history.forEach{it.validated()}
        val all=current.values+spelling.values+dictation.values+history;require(all.map{it.id}.distinct().size==all.size)
    }
    fun run(bookId:String,mode:WordQuizMode)=when(mode){WordQuizMode.MEANING->current[bookId];WordQuizMode.SPELLING->spelling[bookId];WordQuizMode.DICTATION->dictation[bookId]}
    fun withRun(bookId:String,run:MeaningQuiz)=when(run.mode){WordQuizMode.MEANING->copy(current=current+(bookId to run));WordQuizMode.SPELLING->copy(spelling=spelling+(bookId to run));WordQuizMode.DICTATION->copy(dictation=dictation+(bookId to run))}
    fun runs(bookId:String,mode:WordQuizMode=WordQuizMode.MEANING)=(listOfNotNull(run(bookId,mode))+history.filter{it.bookId==bookId && it.mode==mode}).sortedByDescending{it.startedAt}
    fun mistakes(bookId:String,mode:WordQuizMode=WordQuizMode.MEANING):Map<String,Int> = runs(bookId,mode).flatMap{it.wrongWords}.groupingBy{it}.eachCount()
}

/** Uses only licensed/user-provided dictionary text. No invented definitions or model requests. */
object MeaningQuizFactory {
    private val annotations=Regex("\\[[^]]*]")
    private val partOfSpeech=Regex("\\b[a-z]{1,6}\\.")
    private val punctuation=Regex("[\\p{P}\\p{Z}\\p{S}\\s]+")
    private val separators=Regex("[;,；，\\n]")
    fun normalized(value:String)=value.lowercase(Locale.ROOT).replace(annotations,"").replace(partOfSpeech,"").replace(punctuation,"")
    private fun terms(value:String)=value.lowercase(Locale.ROOT).replace(annotations,"").replace(partOfSpeech,"")
        .split(separators).map(::normalized).filter{it.isNotEmpty()}.toSet()
    private data class Candidate(val entry:BookWord,val normal:String,val terms:Set<String>)
    private fun candidate(entry:BookWord)=Candidate(entry,normalized(entry.meaning),terms(entry.meaning))
    private fun overlaps(a:Candidate,b:Candidate)=a.normal.contains(b.normal) || b.normal.contains(a.normal) || a.terms.intersect(b.terms).isNotEmpty()
    fun create(bookId:String,name:String,entries:List<BookWord>,count:Int,now:Long,
        onlyWords:Set<String>?=null,id:String=UUID.randomUUID().toString()):MeaningQuiz {
        require(count in listOf(5,10))
        val random=Random(id.hashCode())
        val pool=entries.distinctBy{it.word}.filter{it.meaning.isNotBlank()}.onEach{it.validated()}.shuffled(random)
        // Bound work for a custom book containing thousands of duplicate/ambiguous definitions.
        val distractors=pool.asSequence().map(::candidate).filter{it.normal.isNotEmpty()}.distinctBy{it.normal}.take(200).toList()
        val questions=pool.asSequence().filter{onlyWords==null || it.word in onlyWords}.take(200).map(::candidate)
            .filter{it.normal.isNotEmpty()}.mapNotNull{target->
            val choices=mutableListOf(target)
            for(other in distractors){
                if(other.entry.word!=target.entry.word && choices.none{overlaps(it,other)})choices+=other
                if(choices.size==4)break
            }
            if(choices.size!=4)null else {
                val ordered=choices.shuffled(random);MeaningQuestion(target.entry.word,ordered.map{it.entry.meaning},ordered.indexOf(target)).validated()
            }
        }.take(count).toList()
        require(questions.isNotEmpty()){"可区分的释义不足，暂时无法出题；请选其他词书或补充释义"}
        return MeaningQuiz(id,bookId,name,now,questions).validated()
    }
}
