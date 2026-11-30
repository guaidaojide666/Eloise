package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.VocabularyWordEntity
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WordbookBrowsingTest {
    @get:Rule val temp=TemporaryFolder()
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun repo(dir:File=temp.newFolder())=WordbookRepository(dir,{File(assets,it).readText()})
    @Test fun realIeltsBookIncludesBothSidesOfAggregateBoundaryAndAllTheWayToZoology()=runBlocking {
        val r=repo();r.load();val original=r.entries("ielts")
        val shown=WordbookBrowsing.filter(original,emptySet(),emptySet())
        assertEquals(5038,shown.size);assertEquals("aggregate",shown[99].word);assertEquals("aggressive",shown[100].word)
        assertEquals("zoology",shown.last().word);assertEquals(original,shown)
    }
    @Test fun everyPresetCanBeBrowsedToItsActualFinalEntryAndSearchedBeyondFirstHundred()=runBlocking {
        val r=repo();r.load()
        for(id in WordbookCatalog.ids-"personal"){
            val entries=r.entries(id);val shown=WordbookBrowsing.filter(entries,emptySet(),emptySet())
            assertEquals(entries.size,shown.size);assertEquals(entries.last(),shown.last())
            assertTrue(WordbookBrowsing.filter(entries,emptySet(),emptySet(),entries.last().word).contains(entries.last()))
        }
    }
    @Test fun studyAndFavoriteFiltersRemainSeparateAndSearchIncludesHiddenChineseMeanings() {
        val entries=listOf(BookWord("apple","苹果"),BookWord("book","书"),BookWord("carry","携带"))
        val studying=setOf("apple");val favorites=setOf("book")
        assertEquals(listOf("book","carry"),WordbookBrowsing.filter(entries,studying,favorites,filter=BookWordFilter.NEW).map{it.word})
        assertEquals(listOf("apple"),WordbookBrowsing.filter(entries,studying,favorites,filter=BookWordFilter.STUDYING).map{it.word})
        assertEquals(listOf("book"),WordbookBrowsing.filter(entries,studying,favorites,filter=BookWordFilter.FAVORITE).map{it.word})
        assertEquals(listOf(entries[0]),WordbookBrowsing.filter(entries,studying,favorites," APPLE "))
        assertEquals(listOf(entries[2]),WordbookBrowsing.filter(entries,studying,favorites,"携带"))
        assertTrue(WordbookBrowsing.filter(entries,studying,favorites,"book",BookWordFilter.STUDYING).isEmpty())
    }
    @Test fun reverseOrderAndLetterJumpUseActualFilteredListWithoutMutatingInput() {
        val entries=listOf(BookWord("zoo"),BookWord("aggressive"),BookWord("aggregate"),BookWord("book"))
        val before=entries.toList();val reverse=WordbookBrowsing.filter(entries,emptySet(),emptySet(),order=BookWordOrder.ZA)
        assertEquals(listOf("zoo","book","aggressive","aggregate"),reverse.map{it.word})
        assertEquals(2,WordbookBrowsing.letterIndex(reverse,'A'));assertEquals(-1,WordbookBrowsing.letterIndex(reverse,'X'))
        assertEquals(before,entries)
    }
    @Test fun selectedBatchSizeSkipsExistingTargetsWithoutTouchingFsrsOrEvidence() {
        val entries=('a'..'z').map{BookWord(it.toString())}
        val cards=listOf(VocabularyWordEntity("a","a","","旧释义",fsrsStability=8.3,nextReviewEpochMs=123))
        val copy=cards.toList()
        for(count in listOf(5,10,20,50)){
            val batch=WordbookBrowsing.newTargets(entries,cards,count)
            assertEquals(minOf(count,25),batch.size);assertFalse(batch.any{it.word=="a"})
        }
        assertEquals(copy,cards);assertTrue(runCatching{WordbookBrowsing.newTargets(entries,cards,0)}.isFailure)
    }
    @Test fun favoritesSurviveColdReloadAndBackupWithoutChangingMembership()=runBlocking {
        val dir=temp.newFolder();val r=repo(dir);r.load();val entries=r.entries("ielts");r.select("ielts");r.favorite("aggregate",true)
        val fresh=repo(dir);fresh.load();assertEquals(setOf("aggregate"),fresh.state.value.data.favorites);assertEquals(entries,fresh.entries("ielts"))
        val restored=repo();restored.load();restored.restore(fresh.export());assertEquals(fresh.state.value.data,restored.state.value.data)
        restored.reset("ielts");assertTrue("aggregate" in restored.state.value.data.favorites)
        restored.favorite("aggregate",false);assertTrue(restored.state.value.data.favorites.isEmpty())
    }
    @Test fun oldBackupsKeepTheirDefaultEncodingAndRestoreWithNoFavorites()=runBlocking {
        val r=repo();r.load();val old=r.export();assertFalse(old.contains("favorites"))
        r.favorite("aggregate",true);r.restore(old);assertTrue(r.state.value.data.favorites.isEmpty())
        assertEquals(WordbookData(),EloiseJson.instance.decodeFromString<WordbookData>(old))
    }
    @Test fun invalidFavoriteOrBackupNeverOverwritesValidFile()=runBlocking {
        val dir=temp.newFolder();val r=repo(dir);r.load();r.favorite("aggregate",true)
        val file=File(dir,"wordbooks.json");val before=file.readBytes()
        assertTrue(runCatching{r.favorite("Two words",true)}.isFailure)
        assertTrue(runCatching{r.restore(r.export().replace("aggregate","Uppercase"))}.isFailure)
        assertArrayEquals(before,file.readBytes())
    }
    @Test fun previewForwardsNormalAndSlowSpeedAndNeverStartsWhileOtherVoiceWorkIsActive()=runBlocking {
        var allowed=false;val speeds=mutableListOf<Double>();var played=0
        val preview=WordbookAudioPreview(this,{allowed},{_,speed->speeds+=speed;File("preview.wav")},{_,current->assertTrue(current());played++},{})
        preview.start("aggregate");yield();assertNotNull(preview.state.value.error);assertTrue(speeds.isEmpty())
        allowed=true;preview.start("aggregate");yield();preview.start("aggregate",.8);yield()
        assertEquals(listOf(1.0,.8),speeds);assertEquals(2,played);assertFalse(preview.state.value.busy)
    }
    @Test fun closingPreviewRejectsALateNonCancellableSynthesisAndDoesNotPlay()=runBlocking {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var played=false
        val preview=WordbookAudioPreview(this,{true},{_,_->entered.complete(Unit);withContext(NonCancellable){release.await()};File("late.wav")},{_,_->played=true},{})
        preview.start("aggregate");entered.await();preview.stop();release.complete(Unit);coroutineContext.job.children.toList().forEach{it.join()}
        assertFalse(played);assertFalse(preview.state.value.busy);assertNull(preview.state.value.error)
    }
    @Test fun staleFirstPreviewCannotReplaceOrStopTheSecondPreviewState()=runBlocking {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val secondPlaying=CompletableDeferred<Unit>();val finish=CompletableDeferred<Unit>()
        val played=mutableListOf<String>()
        val preview=WordbookAudioPreview(this,{true},{word,_->if(word=="aggregate"){entered.complete(Unit);withContext(NonCancellable){release.await()}};File(word)},
            {file,_->played+=file.name;secondPlaying.complete(Unit);finish.await()},{})
        preview.start("aggregate");entered.await();preview.start("aggressive");secondPlaying.await();release.complete(Unit);yield()
        assertTrue(preview.state.value.playing);assertEquals(listOf("aggressive"),played)
        finish.complete(Unit);coroutineContext.job.children.toList().forEach{it.join()};assertFalse(preview.state.value.busy)
    }
    @Test fun previewFailureShowsSafeErrorAndCanBeRetried()=runBlocking {
        var fail=true;var played=false
        val preview=WordbookAudioPreview(this,{true},{_,_->if(fail)error("Private service response");File("preview.wav")},{_,_->played=true},{})
        preview.start("aggregate");yield();assertNotNull(preview.state.value.error);assertFalse(preview.state.value.error!!.contains("Private"));assertFalse(played)
        fail=false;preview.start("aggregate");yield();assertTrue(played);assertNull(preview.state.value.error)
    }
}
