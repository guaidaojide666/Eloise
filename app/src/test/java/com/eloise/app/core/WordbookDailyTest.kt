package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.storage.VocabularyWordEntity
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WordbookDailyTest {
    @get:Rule val temp=TemporaryFolder()
    private val day=LocalDate.of(2026,11,30)
    private val entries=listOf("apple","book","coffee","dance","early","fair","green").map{BookWord(it,"释义")}
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun repo(dir:File)=WordbookRepository(dir,{File(assets,it).readText()})
    @Test fun newSelectionExcludesGlobalCardsIncludingOtherBooksAndNeverMutatesThem(){
        val card=VocabularyWordEntity("apple","Apple","n.","个人释义",fsrsStability=8.0,nextReviewEpochMs=900)
        val plan=WordbookDaily.create(5,entries+entries,listOf(card),100,day)
        assertEquals(listOf("book","coffee","dance","early","fair"),plan.words.map{it.word})
        assertEquals(8.0,card.fsrsStability,0.0);assertEquals(900L,card.nextReviewEpochMs)
    }
    @Test fun onlyMatchingCommittedReviewCountsAsCompleteAndOtherCardsAreShared(){
        val plan=WordbookDaily.create(5,entries,emptyList(),100,day)
        val members=entries.map{it.word}.toSet()
        assertEquals(NewWordStatus.READY,plan.status("apple",members,emptySet(),setOf("unrelated")))
        assertEquals(NewWordStatus.SHARED,plan.status("apple",members,setOf("apple"),emptySet()))
        assertEquals(NewWordStatus.REMOVED,plan.status("apple",emptySet(),emptySet(),emptySet()))
        assertEquals(NewWordStatus.COMPLETED,plan.status("apple",emptySet(),setOf("apple"),setOf(plan.reviewId("apple"))))
        assertTrue(runCatching{plan.reviewId("unknown")}.isFailure)
    }
    @Test fun independentQuotasFrozenPlanAndSameDayIdempotenceSurviveRestartAndBackup()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load()
        r.setDailyQuota("cet4",5);r.setDailyQuota("ielts",30)
        r.startDaily("cet4",emptyList(),100,day)
        val frozen=r.state.value.data.daily.getValue("cet4").plan!!
        r.setDailyQuota("cet4",50);r.startDaily("cet4",emptyList(),200,day,true)
        assertEquals(frozen,r.state.value.data.daily.getValue("cet4").plan)
        val restored=repo(dir);restored.load()
        assertEquals(r.state.value.data,restored.state.value.data)
        assertEquals(30,restored.state.value.data.daily.getValue("ielts").quota)
        assertEquals(5,frozen.words.size);assertEquals(50,restored.state.value.data.daily.getValue("cet4").quota)
        val imported=repo(temp.newFolder());imported.load();imported.restore(r.export())
        assertEquals(r.state.value.data,imported.state.value.data)
    }
    @Test fun dayRolloverRequiresExplicitReplacementAndUsesFreshGlobalCards()=runBlocking{
        val r=repo(temp.newFolder());r.load();val id=r.create("旅行",entries)
        r.setDailyQuota(id,5);r.startDaily(id,emptyList(),100,day)
        val first=r.state.value.data.daily.getValue(id).plan!!
        assertTrue(runCatching{r.startDaily(id,emptyList(),200,day.plusDays(1))}.isFailure)
        assertEquals(first,r.state.value.data.daily.getValue(id).plan)
        r.startDaily(id,listOf(entries.first().target()),200,day.plusDays(1),true)
        val next=r.state.value.data.daily.getValue(id).plan!!
        assertNotEquals(first.id,next.id);assertEquals(day.plusDays(1).toString(),next.date)
        assertFalse(next.words.any{it.word=="apple"})
        r.delete(id);assertFalse(id in r.state.value.data.daily)
    }
    @Test fun malformedPlanOrUnknownBookCannotReplaceGoodBytesAndOldBackupsStillLoad()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();r.setDailyQuota("ielts",5)
        val before=File(dir,"wordbooks.json").readBytes()
        for(quota in listOf(-1,0,6,500))assertTrue(runCatching{r.setDailyQuota("ielts",quota)}.isFailure)
        assertTrue(runCatching{r.setDailyQuota("personal",5)}.isFailure)
        assertTrue(runCatching{r.setDailyQuota("unknown",5)}.isFailure)
        assertArrayEquals(before,File(dir,"wordbooks.json").readBytes())
        val old="""{"version":1,"selectedId":"ielts","format":"eloise.wordbooks"}"""
        r.restore(old);assertTrue(r.state.value.data.daily.isEmpty())
        assertTrue(runCatching{WordbookDaily.create(5,entries,emptyList(),100,day).copy(words=entries).validated()}.isFailure)
    }
}
