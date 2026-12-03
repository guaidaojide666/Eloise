package com.eloise.app.core.learning

import com.eloise.app.core.storage.VocabularyWordEntity
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.Serializable

enum class NewWordStatus { READY, COMPLETED, SHARED, REMOVED }

/** Frozen introductions, separate from speaking level and from evidence of spoken use. */
@Serializable data class WordbookDailyPlan(
    val id:String, val date:String, val createdAt:Long, val quota:Int, val words:List<BookWord>
) {
    fun validated()=apply {
        require(UUID.fromString(id).toString()==id);LocalDate.parse(date)
        require(createdAt>=0 && quota in WordbookDaily.QUOTAS && words.size<=quota)
        require(words.map{it.word}.distinct().size==words.size);words.forEach{it.validated()}
    }
    fun reviewId(word:String):String {require(words.any{it.word==word});return "new_${id}_$word"}
    fun status(word:String,members:Set<String>,cards:Set<String>,reviews:Set<String>):NewWordStatus = when {
        reviewId(word) in reviews -> NewWordStatus.COMPLETED
        word !in members -> NewWordStatus.REMOVED
        word in cards -> NewWordStatus.SHARED
        else -> NewWordStatus.READY
    }
}

@Serializable data class WordbookDaily(val quota:Int=20,val plan:WordbookDailyPlan?=null) {
    fun validated()=apply{require(quota in QUOTAS);plan?.validated()}
    companion object {
        val QUOTAS=listOf(5,10,20,30,50)
        fun create(quota:Int,entries:List<BookWord>,cards:List<VocabularyWordEntity>,now:Long,date:LocalDate):WordbookDailyPlan {
            require(quota in QUOTAS)
            val known=cards.map{it.wordLower}.toSet()
            return WordbookDailyPlan(UUID.randomUUID().toString(),date.toString(),now,quota,
                entries.distinctBy{it.word}.sortedBy{it.word}.filter{it.word !in known}.take(quota)).validated()
        }
    }
}
