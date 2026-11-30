package com.eloise.app.core

import com.eloise.app.core.call.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.UUID

class CallReportsTest {
    private fun report() = CallReport(UUID.randomUUID().toString(),1_700_000_000_000,12_000,"主动挂断",
        listOf(CallLine("a",ChatRole.USER,"I had a good day.",audioPath="private.wav"),CallLine("b",ChatRole.ASSISTANT,"That sounds nice.",interrupted=true)))
    @Test fun savedReportReopensAndDeletionTouchesOnlyItsOwnRecord()=runBlocking {
        val dir=Files.createTempDirectory("call-store").toFile()
        try {
            val store=CallReportStore(dir);val first=report();val second=report().copy(startedAt=first.startedAt+1)
            store.save(first);store.save(second)
            val reopened=CallReportStore(dir);reopened.refresh()
            assertEquals(listOf(second,first),reopened.reports.value)
            assertEquals(1,first.spokenTurns)
            assertTrue(runCatching{store.save(first.copy(id="../../escape"))}.isFailure)
            assertTrue(runCatching{store.delete("../escape")}.isFailure)
            store.delete(first.id);assertEquals(listOf(second),store.reports.value)
        }finally{dir.listFiles().orEmpty().forEach{it.delete()};dir.delete()}
    }
    @Test fun damagedFilesAndTemporaryWritesCannotHideGoodReports()=runBlocking {
        val dir=Files.createTempDirectory("call-store").toFile()
        try {
            val store=CallReportStore(dir);val good=report();store.save(good)
            dir.resolve("damaged.json").writeText("{broken")
            dir.resolve("pending.tmp").writeText("{}")
            store.refresh();assertEquals(listOf(good),store.reports.value)
            assertTrue(runCatching{store.save(good.copy(lines=good.lines+good.lines.first()))}.isFailure)
            assertEquals(listOf(good),store.reports.value)
        }finally{dir.listFiles().orEmpty().forEach{it.delete()};dir.delete()}
    }
    @Test fun recapRejectsInventedOrDuplicateIdsAndNeverSendsAudioPaths()=runBlocking {
        val source=report();var response="";var prompt=""
        val fake=object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String {prompt=userPrompt;return response}
        }
        val generator=CallRecapGenerator(fake){"test"}
        val good=CallRecap("聊了今天的感受。","I enjoyed a walk.","我喜欢散步。",listOf(CallTranslation("a","我今天过得不错。"),CallTranslation("b","听起来不错。")))
        response=EloiseJson.instance.encodeToString(good)
        assertEquals(good,generator.generate(source));assertFalse(prompt.contains("private.wav"))
        response=EloiseJson.instance.encodeToString(good.copy(translations=listOf(good.translations[0],good.translations[0])))
        assertTrue(runCatching{generator.generate(source)}.isFailure)
        response=EloiseJson.instance.encodeToString(good.copy(translations=listOf(CallTranslation("made-up","虚构"))))
        assertTrue(runCatching{generator.generate(source)}.isFailure)
    }
    @Test fun recapUsesOnlyTheRecentBoundedTranscriptAndRejectsEmptyCalls()=runBlocking {
        val fake=object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Empty call must not contact model")
        }
        val generator=CallRecapGenerator(fake){"test"}
        val source=report().copy(lines=(0..80).map{CallLine("line-$it",ChatRole.USER,"x".repeat(500))})
        val selected=generator.selected(source)
        assertEquals(32,selected.size);assertEquals("line-80",selected.last().id);assertEquals("line-49",selected.first().id)
        assertTrue(runCatching{generator.generate(source.copy(lines=emptyList()))}.isFailure)
    }
}
