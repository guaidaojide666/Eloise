package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WordbookCollectionsTest {
    @get:Rule val temp=TemporaryFolder()
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun repo(dir:File=temp.newFolder())=WordbookRepository(dir,{File(assets,it).readText()})
    @Test fun repeatedFavoritePreservesOriginalDateAndRefavoriteStartsNewDate()=runBlocking{
        val r=repo();r.load();r.favorite("coffee",true,10);r.favorite("coffee",true,20)
        assertEquals(10L,r.state.value.data.favoriteTimes["coffee"])
        r.favorite("coffee",false,30);assertTrue(r.state.value.data.favoriteTimes.isEmpty())
        r.favorite("coffee",true,40);assertEquals(40L,r.state.value.data.favoriteTimes["coffee"])
    }
    @Test fun legacyFavoriteDateRemainsUnknownUntilRemovedAndSelectedAgain()=runBlocking{
        val r=repo();r.load();r.restore(EloiseJson.instance.encodeToString(WordbookData(favorites=setOf("coffee"))));r.favorite("coffee",true,50)
        assertTrue(r.state.value.data.favoriteTimes.isEmpty())
        assertEquals("日期未知",WordbookBrowsing.favoriteDate("coffee",r.state.value.data.favoriteTimes))
        r.favorite("coffee",false,60);r.favorite("coffee",true,70);assertEquals(70L,r.state.value.data.favoriteTimes["coffee"])
    }
    @Test fun batchFavoriteUsesOneDateAndRetainsExistingAndUnknownDates()=runBlocking{
        val r=repo();r.load();r.restore(EloiseJson.instance.encodeToString(WordbookData(favorites=setOf("book"))));r.favorite("apple",true,10)
        r.favoriteMany(setOf("apple","book","coffee"),true,20)
        assertEquals(mapOf("apple" to 10L,"coffee" to 20L),r.state.value.data.favoriteTimes)
        r.favoriteMany(setOf("apple","book"),false,30);assertEquals(setOf("coffee"),r.state.value.data.favorites)
        assertEquals(mapOf("coffee" to 20L),r.state.value.data.favoriteTimes)
    }
    @Test fun invalidBatchAndInvalidDatesCannotOverwriteValidBytes()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();r.favorite("coffee",true,10);val file=File(dir,"wordbooks.json");val bytes=file.readBytes()
        for(action in listOf<suspend()->Unit>(
            {r.favoriteMany(emptySet(),true,20)}, {r.favoriteMany(setOf("apple","Two words"),true,20)},
            {r.favoriteMany((0..200).map{"word"+('a'+it/26)+('a'+it%26)}.toSet(),true,20)},
            {r.favorite("coffee",true,-1)}, {r.restore(r.export().replace("\"coffee\":10","\"coffee\":253402300800000"))}
        )){assertTrue(runCatching{action()}.isFailure);assertArrayEquals(bytes,file.readBytes())}
    }
    @Test fun timestampsMustBelongToActualFavoritesAndRemainBounded(){
        assertTrue(runCatching{WordbookData(favoriteTimes=mapOf("coffee" to 1L)).validated()}.isFailure)
        assertTrue(runCatching{WordbookData(favorites=setOf("coffee"),favoriteTimes=mapOf("coffee" to -1L)).validated()}.isFailure)
        WordbookData(favorites=setOf("coffee"),favoriteTimes=mapOf("coffee" to 0L)).validated()
    }
    @Test fun dateOrderFiltersWholeBookAndKeepsUnknownDatesLastWithStableTies(){
        val entries=listOf(BookWord("zoo"),BookWord("apple"),BookWord("book"),BookWord("coffee"))
        val times=mapOf("book" to 2L,"apple" to 2L,"coffee" to 3L)
        val sorted=WordbookBrowsing.filter(entries,emptySet(),entries.map{it.word}.toSet(),filter=BookWordFilter.FAVORITE,order=BookWordOrder.FAVORITED,favoriteTimes=times)
        assertEquals(listOf("coffee","apple","book","zoo"),sorted.map{it.word})
        assertEquals(listOf(BookWord("apple")),WordbookBrowsing.filter(entries,emptySet(),setOf("apple"),"app",BookWordFilter.FAVORITE,BookWordOrder.FAVORITED,times))
        assertEquals("zoo",entries.first().word)
    }
    @Test fun groupDateUsesDeviceTimezoneInsteadOfInventingAnOldCollectionDate(){
        val epoch=java.time.Instant.parse("2026-12-01T00:30:00Z").toEpochMilli()
        assertEquals("2026-12-01",WordbookBrowsing.favoriteDate("book",mapOf("book" to epoch),ZoneId.of("Asia/Shanghai")))
        assertEquals("2026-11-30",WordbookBrowsing.favoriteDate("book",mapOf("book" to epoch),ZoneId.of("America/Los_Angeles")))
        assertEquals("日期未知",WordbookBrowsing.favoriteDate("coffee",emptyMap(),ZoneId.of("UTC")))
    }
    @Test fun batchRemovalOnlyChangesChosenCustomBookAndKeepsFavoritesAndPractice()=runBlocking{
        val r=repo();r.load();val words=listOf(BookWord("apple","苹果"),BookWord("coffee","咖啡"),BookWord("book","书"))
        val one=r.create("一",words);val two=r.create("二",words);r.favoriteMany(setOf("apple","coffee"),true,10)
        r.startQuiz(one,emptyList(),5,10,mode=WordQuizMode.DICTATION);val before=r.state.value.data
        r.removeMany(one,setOf("apple","coffee"));assertEquals(listOf(BookWord("book","书")),r.entries(one));assertEquals(words,r.entries(two))
        assertEquals(before.favorites,r.state.value.data.favorites);assertEquals(before.favoriteTimes,r.state.value.data.favoriteTimes);assertEquals(before.practice,r.state.value.data.practice)
    }
    @Test fun builtinBatchRemovalAndResetPreserveCollectionDatesAndRejectStaleScopesAtomically()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();val original=r.entries("ielts");val chosen=original.take(2).map{it.word}.toSet()
        r.favoriteMany(chosen,true,10);r.put("ielts",listOf(BookWord("madeupword","自建词")));r.removeMany("ielts",chosen+"madeupword")
        assertTrue(r.entries("ielts").none{it.word in chosen || it.word=="madeupword"})
        val file=File(dir,"wordbooks.json");val bytes=file.readBytes()
        for(id in listOf("personal","missing","ielts")){assertTrue(runCatching{r.removeMany(id,chosen)}.isFailure);assertArrayEquals(bytes,file.readBytes())}
        r.reset("ielts");assertEquals(original,r.entries("ielts"));assertEquals(chosen.associateWith{10L},r.state.value.data.favoriteTimes)
    }
    @Test fun backupAndColdReloadRetainDatesWhileLegacyEncodingIsUnchanged()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();val legacy=r.export();assertFalse(legacy.contains("favoriteTimes"))
        r.favoriteMany(setOf("apple","coffee"),true,123);val copy=repo(dir);copy.load();assertEquals(r.state.value.data,copy.state.value.data)
        val restored=repo();restored.load();restored.restore(r.export());assertEquals(copy.state.value.data,restored.state.value.data)
        restored.restore(legacy);assertTrue(restored.state.value.data.favoriteTimes.isEmpty());assertEquals(legacy,restored.export())
    }
}
