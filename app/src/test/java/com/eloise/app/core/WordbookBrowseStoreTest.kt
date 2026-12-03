package com.eloise.app.core

import com.eloise.app.core.learning.*
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WordbookBrowseStoreTest {
    @get:Rule val temp=TemporaryFolder()
    @Test fun eachBookRemembersItsQueryFiltersOrderAnchorAndOffsetAcrossRestart()=runBlocking {
        val dir=temp.newFolder();val store=WordbookBrowseStore(dir);store.load()
        val one=BookBrowsePosition("ag",BookWordFilter.ALL,BookWordOrder.ZA,true,"aggregate",100,17)
        val two=BookBrowsePosition("书",BookWordFilter.FAVORITE,BookWordOrder.AZ,false,"book",3,4)
        store.update("ielts",one);store.update("cet4",two);store.flush()
        val restored=WordbookBrowseStore(dir);restored.load()
        assertEquals(one,restored.get("ielts"));assertEquals(two,restored.get("cet4"))
        assertEquals(BookBrowsePosition(),restored.get("personal"))
        assertTrue(dir.listFiles()!!.none{it.name.endsWith(".tmp")})
    }
    @Test fun stableWordAnchorWinsAfterReorderingOrInsertionAndDeletionFallsBackSafely(){
        val position=BookBrowsePosition(anchor="book",index=99,offset=14)
        assertEquals(1,position.indexIn(listOf(BookWord("apple"),BookWord("book"))))
        assertEquals(0,position.indexIn(listOf(BookWord("book"),BookWord("apple"))))
        assertEquals(1,position.indexIn(listOf(BookWord("apple"),BookWord("coffee"))))
        assertEquals(0,position.indexIn(emptyList()))
    }
    @Test fun corruptOrFutureStorageBlocksWritesAndKeepsOriginalForRecovery()=runBlocking{
        for(raw in listOf("broken","{\"version\":99}","{\"books\":{\"unknown\":{}}}")){
            val dir=temp.newFolder();val file=File(dir,"browsing.json").apply{writeText(raw)}
            val store=WordbookBrowseStore(dir);store.load();assertFalse(store.state.value.loaded);assertNotNull(store.state.value.issue)
            store.update("ielts",BookBrowsePosition());store.flush();assertEquals(raw,file.readText())
        }
    }
    @Test fun badPositionsAndUnknownIdsDoNotChangeCommittedFile()=runBlocking{
        val dir=temp.newFolder();val store=WordbookBrowseStore(dir);store.load();store.update("cet4",BookBrowsePosition(anchor="book"));store.flush()
        val file=File(dir,"browsing.json");val bytes=file.readBytes()
        for(position in listOf(BookBrowsePosition(index=-1),BookBrowsePosition(offset=10001),BookBrowsePosition(query="x".repeat(201)),BookBrowsePosition(anchor="../file"))){
            assertTrue(runCatching{store.update("cet4",position)}.isFailure)
        }
        assertTrue(runCatching{store.update("unknown",BookBrowsePosition())}.isFailure)
        store.flush();assertArrayEquals(bytes,file.readBytes())
    }
}
