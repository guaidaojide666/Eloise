package com.eloise.app.core

import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.*
import com.eloise.app.core.storage.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.*

class ChatReplyModeTest {
    @get:Rule val temp=TemporaryFolder()
    private fun request(streaming:Boolean)=ChatStreamRequest("deepseek-chat",listOf(ChatMessage(ChatRole.SYSTEM,"Keep it natural."),ChatMessage(ChatRole.USER,"Hello")),streaming=streaming)
    private fun response(content:String="A complete reply.")="""{"choices":[{"message":{"role":"assistant","content":"$content","reasoning_content":"Do not display this internal reasoning"},"finish_reason":"stop"}]}"""
    private fun adapter(server:MockWebServer,client:OkHttpClient=OkHttpClient())=DeepSeekChatAdapter(client,{server.url("/").toString()},{"local-protocol-test-token"})
    private fun archive(manifest:String)=ByteArrayOutputStream().also{out->ZipOutputStream(out).use{zip->
        zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest.toByteArray());zip.closeEntry()}}.toByteArray()

    @Test fun completeReplyUsesPlainChatJsonAndEmitsOneWholeTextFollowedByCompletion()=runBlocking {
        val server=MockWebServer();server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody("\n\n"+response("Hello. A second sentence.")));server.start()
        try {
            val events=adapter(server).streamChat(request(false)).toList()
            assertEquals(listOf(ChatStreamEvent.TextDelta("Hello. A second sentence."),ChatStreamEvent.Completed("stop")),events)
            val sent=server.takeRequest();val body=Json.parseToJsonElement(sent.body.readUtf8()).jsonObject
            assertFalse(body.getValue("stream").jsonPrimitive.boolean);assertEquals("application/json",sent.getHeader("Accept"))
            assertEquals("/chat/completions",sent.path)
            assertFalse("response_format" in body);assertFalse("thinking" in body)
            assertEquals(listOf("system","user"),body.getValue("messages").jsonArray.map{it.jsonObject.getValue("role").jsonPrimitive.content})
            assertFalse(events.toString().contains("internal reasoning"))
        }finally{server.shutdown()}
    }
    @Test fun streamingStillUsesSseAndPreservesIncrementalDeltas()=runBlocking {
        val server=MockWebServer();server.enqueue(MockResponse().setHeader("Content-Type","text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"Hello. \"}}]}\n\n"+
            "data: {\"choices\":[{\"delta\":{\"content\":\"Again.\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n"));server.start()
        try {
            assertEquals(listOf(ChatStreamEvent.TextDelta("Hello. "),ChatStreamEvent.TextDelta("Again."),ChatStreamEvent.Completed("stop")),adapter(server).streamChat(request(true)).toList())
            val sent=server.takeRequest();assertEquals("text/event-stream",sent.getHeader("Accept"))
            assertTrue(Json.parseToJsonElement(sent.body.readUtf8()).jsonObject.getValue("stream").jsonPrimitive.boolean)
        }finally{server.shutdown()}
    }
    @Test fun incompleteJsonBodyDoesNotLeakPartialTextAndCancellationClosesTheRequest()=runBlocking {
        val server=MockWebServer();server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));server.start()
        val client=OkHttpClient();val events=java.util.concurrent.CopyOnWriteArrayList<ChatStreamEvent>()
        val job=launch(Dispatchers.Default){adapter(server,client).streamChat(request(false)).collect{events+=it}}
        try {
            assertNotNull(server.takeRequest(5,TimeUnit.SECONDS))
            assertTrue(events.isEmpty())
            withTimeout(5000){job.cancelAndJoin()}
            withTimeout(5000){while(client.dispatcher.runningCallsCount()>0)delay(10)}
            assertTrue(events.isEmpty());assertTrue(job.isCancelled)
        }finally{job.cancelAndJoin();client.connectionPool.evictAll();server.shutdown()}
    }
    @Test fun invalidOrEmptyCompleteResponsesFailWithoutPublishingTextOrSuccessfulCompletion()=runBlocking {
        val server=MockWebServer();server.start()
        try {
            val bodies=listOf("broken","{}","""{"choices":[]}""",response(""),response("   "),
                """{"choices":[{"message":{"content":42},"finish_reason":"stop"}]}""",
                """{"choices":[{"message":{"content":null,"reasoning_content":"reasoning only"}}]}""")
            for(body in bodies){server.enqueue(MockResponse().setBody(body));val received=mutableListOf<ChatStreamEvent>()
                val result=runCatching{adapter(server).streamChat(request(false)).collect{received+=it}}
                assertTrue(result.exceptionOrNull() is IOException);assertTrue(received.isEmpty())}
        }finally{server.shutdown()}
    }
    @Test fun httpFailureAndOversizedJsonDoNotStartAnyReply()=runBlocking {
        val server=MockWebServer();server.start()
        try {
            for(reply in listOf(MockResponse().setResponseCode(503).setBody("Unavailable"),MockResponse().setBody(" ".repeat(2*1024*1024+1)))) {
                server.enqueue(reply);val received=mutableListOf<ChatStreamEvent>()
                assertTrue(runCatching{adapter(server).streamChat(request(false)).collect{received+=it}}.exceptionOrNull() is IOException)
                assertTrue(received.isEmpty())
            }
        }finally{server.shutdown()}
    }
    @Test fun newDefaultKeepsLegacySettingsSerializationExactlyAndNonDefaultRoundTrips() {
        val old="""{"initiative":-3,"listeningMode":true}"""
        val decoded=EloiseJson.instance.decodeFromString<SessionPracticeSettings>(old)
        assertTrue(decoded.streamReplies);assertEquals(old,EloiseJson.instance.encodeToString(decoded))
        val complete=decoded.copy(streamReplies=false)
        val json=EloiseJson.instance.encodeToString(complete)
        assertTrue(json.contains("\"streamReplies\":false"));assertEquals(complete,EloiseJson.instance.decodeFromString<SessionPracticeSettings>(json))
        assertFalse(complete.instructions().contains("stream"))
        val patient=complete.copy(turnPatience=com.eloise.app.core.audio.TurnPatience.PATIENT)
        assertEquals(patient,EloiseJson.instance.decodeFromString<SessionPracticeSettings>(EloiseJson.instance.encodeToString(patient)))
        assertFalse(patient.instructions().contains("PATIENT"))
    }
    @Test fun preFeatureCurrentChatAndHistoryZipChecksumsStillImport()=runBlocking {
        // This literal payload deliberately predates streamReplies; it is not encoded by current models.
        val session="""{"version":1,"sessionId":"legacy-reply-mode","bubbles":[{"id":"u","role":"USER","text":"Hello","isStreaming":false,"isAssessingPronunciation":false,"assistedRead":false,"replyInterrupted":false,"audioUnavailable":false}],"practiceSettings":{"initiative":-3,"listeningMode":true}}"""
        val root=temp.newFolder();val chats=ChatBackupRepository(root,root.resolve("cache"));val history=ChatHistoryRepository(root.resolve("history"),listOf(root.resolve("utterance_recordings")))
        val payload="""{"session":$session,"recordings":[],"missingRecordings":0}"""
        val canonical=payload
        val current=root.resolve("current").apply{mkdirs()};current.resolve("current.json").writeText(session)
        val legacy=ChatSessionStore(current,listOf(root.resolve("utterance_recordings"))).load()!!
        assertTrue(legacy.practiceSettings.streamReplies)
        val id=Hashing.sha256Hex(session);root.resolve("history").mkdirs()
        root.resolve("history/$id.json").writeText("""{"version":1,"id":"$id","title":"Legacy","savedAt":1,"session":$session}""")
        assertTrue(history.load(id).practiceSettings.streamReplies)
        assertEquals(id,history.archive(legacy))
        val manifest="""{"format":"eloise.chat","version":1,"payloadSha256":"${Hashing.sha256Hex(canonical)}","payload":$canonical}"""
        chats.prepare(archive(manifest).inputStream()).use{assertTrue(it.payload.session.practiceSettings.streamReplies)}
        val historyPayload="""{"entries":[{"sourceId":"${"a".repeat(64)}","title":"Legacy","savedAt":1,"chat":$canonical}]}"""
        val historyManifest="""{"format":"eloise.chat-history","version":1,"payloadSha256":"${Hashing.sha256Hex(historyPayload)}","payload":$historyPayload}"""
        val backups=ChatHistoryBackupRepository(history,chats,root,root.resolve("history-cache"))
        backups.prepare(archive(historyManifest).inputStream()).use{assertEquals(HistoryMergeResult(0,1),backups.restore(it))}
        assertTrue(history.load(history.list().single().id).practiceSettings.streamReplies)
    }
    @Test fun completeModePersistsThroughCurrentStoreHistoryAndBothZipFormats()=runBlocking {
        val root=temp.newFolder();val roots=listOf(root.resolve("utterance_recordings"))
        val session=SavedChatSession(sessionId="complete-mode",bubbles=listOf(ConversationBubble("u",ChatRole.USER,"Hello")),practiceSettings=SessionPracticeSettings(2,false,false,com.eloise.app.core.audio.TurnPatience.PATIENT))
        val store=ChatSessionStore(root.resolve("current"),roots);store.save(session)
        assertFalse(store.load()!!.practiceSettings.streamReplies)
        val history=ChatHistoryRepository(root.resolve("history"),roots);val id=history.archive(session)!!
        assertFalse(history.load(id).practiceSettings.streamReplies)
        val chats=ChatBackupRepository(root,root.resolve("cache"));val bytes=ByteArrayOutputStream().also{chats.export(session,it)}.toByteArray()
        chats.prepare(bytes.inputStream()).use{assertFalse(it.payload.session.practiceSettings.streamReplies)}
        val backups=ChatHistoryBackupRepository(history,chats,root,root.resolve("history-cache"))
        val all=ByteArrayOutputStream().also{backups.export(it)}.toByteArray()
        val target=temp.newFolder();val otherHistory=ChatHistoryRepository(target.resolve("history"),listOf(target.resolve("utterance_recordings")))
        val other=ChatHistoryBackupRepository(otherHistory,ChatBackupRepository(target,target.resolve("cache")),target,target.resolve("history-cache"))
        other.prepare(all.inputStream()).use{other.restore(it)}
        assertFalse(otherHistory.load(otherHistory.list().single().id).practiceSettings.streamReplies)
    }
}
