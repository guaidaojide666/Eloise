package com.eloise.app.core

import com.eloise.app.core.context.*
import com.eloise.app.core.pipeline.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.*
import com.eloise.app.core.storage.*
import java.io.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionManagementTest {
    @get:Rule val temp=TemporaryFolder()
    private var time=100L
    private fun session(id:String="s",more:Boolean=false)=SavedChatSession(sessionId=id,bubbles=listOf(
        ConversationBubble("u",ChatRole.USER,"My brother lives in Kyoto, not Osaka."),
        ConversationBubble("a",ChatRole.ASSISTANT,"We can talk about visiting Kyoto."))+
        if(more)listOf(ConversationBubble("u2",ChatRole.USER,"He likes tea."))else emptyList())
    private fun repo(dir:File)=ChatHistoryRepository(dir,emptyList(),now={time++})
    private fun overview(s:SavedChatSession)=SessionOverview("用户聊到住在京都的兄弟，以及拜访的话题。",
        listOf(ContextAnchor("u","My brother lives in Kyoto, not Osaka.")),ContextHistory.digest(ContextHistory.sources(s.bubbles)),s.bubbles.size,s.bubbles.size,0,99)

    @Test fun groupedConversationKeepsVersionsAndOrdersPinnedBeforeLatestWithoutLosingUnusableEntries()=runBlocking {
        val repo=repo(temp.newFolder());val first=repo.archive(session())!!;repo.archive(session("s",true));val other=repo.archive(session("other"))!!
        repo.setPinned(first,true)
        val groups=groupConversations(repo.list());assertEquals(2,groups.size)
        assertEquals(2,groups.first{it.latest.sessionId=="s"}.versions.size)
        assertEquals(other,groups.first().latest.id) // Only the current primary version controls the group pin.
        val latest=groups.first{it.latest.sessionId=="s"}.latest.id;repo.setPinned(latest,true)
        assertEquals("s",groupConversations(repo.list()).first().latest.sessionId)
        val invalid=ChatHistoryEntry("bad","Unreadable",100,0,true)
        assertEquals(3,groupConversations(repo.list()+invalid).size)
    }
    @Test fun newCheckpointInheritsTitleAndPinAndOnlyReusesOverviewForUnchangedSources()=runBlocking {
        val repo=repo(temp.newFolder());val s=session();val id=repo.archive(s)!!
        repo.rename(id,"京都与亲友");repo.setPinned(id,true);repo.saveOverview(id,repo.load(id),overview(s))
        val scored=s.copy(bubbles=s.bubbles.map{if(it.role==ChatRole.USER)it.copy(pronunciation=PronunciationAssessmentResult.Unavailable("No model"))else it})
        val scoreId=repo.archive(scored)!!;assertEquals("京都与亲友",repo.details(scoreId).entry.title);assertTrue(repo.details(scoreId).entry.pinned)
        assertEquals(overview(s),repo.details(scoreId).overview)
        val expanded=repo.archive(session("s",true))!!;assertNull(repo.details(expanded).overview)
        assertEquals("京都与亲友",repo.details(expanded).entry.title);assertTrue(repo.details(expanded).entry.pinned)
    }
    @Test fun identicalTimestampsInheritMetadataFromTheSamePrimaryVersionShownInTheUi()=runBlocking {
        val repo=ChatHistoryRepository(temp.newFolder(),emptyList(),now={42})
        val first=session();repo.archive(first)
        repo.archive(first.copy(bubbles=first.bubbles.map{if(it.role==ChatRole.USER)it.copy(pronunciation=PronunciationAssessmentResult.Unavailable("No model"))else it}))
        val primary=groupConversations(repo.list()).single().latest
        repo.rename(primary.id,"同一时间保存");repo.setPinned(primary.id,true)
        val added=repo.archive(session("s",true))!!
        assertEquals("同一时间保存",repo.details(added).entry.title);assertTrue(repo.details(added).entry.pinned)
    }
    @Test fun overviewAndPinAreMetadataAndNeverChangeContentIdentityAudioOrExistingScore()=runBlocking {
        val dir=temp.newFolder();val repo=repo(dir);val id=repo.archive(session())!!;val loaded=repo.load(id)
        repo.saveOverview(id,loaded,overview(loaded));repo.setPinned(id,true);repo.rename(id,"Saved title")
        val fresh=repo(dir);assertEquals(loaded,fresh.load(id));assertEquals(id,fresh.archive(loaded))
        val details=fresh.details(id);assertEquals(overview(loaded),details.overview);assertTrue(details.entry.pinned)
        assertTrue(details.entry.summaryPreview.contains("京都"));assertTrue(details.entry.preview.contains("Kyoto"))
    }
    @Test fun staleOrInventedOverviewCannotOverwriteMetadataAndSourceChangeInvalidatesOverview()=runBlocking {
        val dir=temp.newFolder();val repo=repo(dir);val id=repo.archive(session())!!;val loaded=repo.load(id)
        val raw=File(dir,"$id.json").readBytes()
        assertTrue(runCatching{repo.saveOverview(id,session("other"),overview(loaded))}.isFailure)
        assertTrue(runCatching{repo.saveOverview(id,loaded,overview(loaded).copy(anchors=listOf(ContextAnchor("u","Made up quote"))))}.isFailure)
        assertArrayEquals(raw,File(dir,"$id.json").readBytes())
        assertTrue(runCatching{overview(loaded).validate(session("s",true))}.isFailure)
    }
    @Test fun deleteWholeConversationRetainsOtherConversationAndBlocksAutomaticResurrectionAfterRestart()=runBlocking {
        val dir=temp.newFolder();val repo=repo(dir);val a=repo.archive(session())!!;val b=repo.archive(session("s",true))!!;val other=repo.archive(session("other"))!!
        repo.deleteConversation("s",setOf(a,b));assertEquals(listOf(other),repo.list().map{it.id})
        // Simulate a leftover physical file after committed deletion; recovery must still hide it.
        val fresh=repo(dir);assertNull(fresh.archive(session()));assertNull(fresh.archive(session("s",true)))
        assertEquals(listOf(other),fresh.list().map{it.id})
        assertEquals(a,fresh.archive(session(),restoreDeleted=true));assertTrue(fresh.load(a).bubbles.isNotEmpty())
        assertNull(fresh.archive(session("s",true)))
    }
    @Test fun deletionRejectsAStaleVersionSetBeforeAnyRecordIsHidden()=runBlocking {
        val repo=repo(temp.newFolder());val first=repo.archive(session())!!;val second=repo.archive(session("s",true))!!
        assertTrue(runCatching{repo.deleteConversation("s",setOf(first))}.isFailure)
        assertEquals(setOf(first,second),repo.list().map{it.id}.toSet())
        assertTrue(runCatching{repo.deleteConversation("other",setOf(first,second))}.isFailure)
    }
    @Test fun corruptDeletionLedgerFailsWithoutReplacingOriginalFiles()=runBlocking {
        val dir=temp.newFolder();val repo=repo(dir);val id=repo.archive(session())!!;val file=File(dir,"$id.json");val bytes=file.readBytes()
        val ledger=File(dir,"deleted-conversations.json").apply{writeText("broken")}
        assertTrue(runCatching{repo.list()}.isFailure);assertArrayEquals(bytes,file.readBytes());assertEquals("broken",ledger.readText())
    }
    @Test fun titlePinOverviewAndGroupVersionsSurviveHistoryZipAndDeletedImportsStayDeleted()=runBlocking {
        val root=temp.newFolder();val dir=File(root,"history");val repo=repo(dir)
        val first=repo.archive(session())!!;val second=repo.archive(session("s",true))!!
        repo.rename(second,"京都计划");repo.setPinned(second,true);repo.saveOverview(second,repo.load(second),overview(session("s",true)))
        val chats=ChatBackupRepository(root,File(root,"chat-cache"));val backups=ChatHistoryBackupRepository(repo,chats,root,File(root,"backup-cache"))
        val bytes=ByteArrayOutputStream().also{backups.export(it)}.toByteArray()
        val targetRoot=temp.newFolder();val target=repo(File(targetRoot,"history"));val importer=ChatHistoryBackupRepository(target,
            ChatBackupRepository(targetRoot,File(targetRoot,"chat-cache")),targetRoot,File(targetRoot,"backup-cache"))
        importer.prepare(bytes.inputStream()).use{assertEquals(2,importer.restore(it).added)}
        val group=groupConversations(target.list()).single();assertEquals(2,group.versions.size);assertEquals("京都计划",group.latest.title)
        assertTrue(group.latest.pinned);assertEquals(overview(session("s",true)),target.details(group.latest.id).overview)
        target.deleteConversation("s",group.versions.map{it.id}.toSet())
        importer.prepare(bytes.inputStream()).use{assertEquals(0,importer.restore(it).added)}
        assertTrue(target.list().isEmpty());assertTrue(repo.list().any{it.id==first})
    }
    @Test fun defaultsDoNotAlterLegacyHistoryBackupPayloadSerialization() {
        val payload=ChatBackupPayload(session(),emptyList())
        val item=HistoryBackupItem("a".repeat(64),"title",1,payload)
        val encoded=EloiseJson.instance.encodeToString(item)
        assertFalse(encoded.contains("\"pinned\""));assertFalse(encoded.contains("\"overview\""))
    }
    @Test fun overviewPreparationCoversOpeningMiddleAndEndingWithinByteBudgetAndRespectsCorrections() {
        val service=SessionOverviewService(contextChat(),model={ "test" })
        val s=SavedChatSession(sessionId="long",bubbles=longChatFixture(100).map{it.copy(text=it.text+"😀中文\"".repeat(1000))})
        val input=service.prepare(s);assertTrue(input.excerpts.size<=24);assertEquals("u0",input.excerpts.first().id);assertEquals("a99",input.excerpts.last().id)
        assertTrue(service.prompt(input).toByteArray().size<=16*1024);assertTrue(input.excerpts.all{it.shortened})
        val wrong=session().copy(bubbles=session().bubbles+ConversationBubble("correction",ChatRole.USER,"My brother lives in Sendai.",speechTranscript=SpeechTranscript("My brother lives in Kyoto, not Osaka.","u")))
        val corrected=service.prepare(wrong);assertFalse(corrected.excerpts.any{it.id=="u" || it.id=="a"});assertTrue(corrected.excerpts.single().text.contains("Sendai"))
    }
    @Test fun generatedOverviewRequiresChineseAndQuotesFromActuallySuppliedExcerpts()=runBlocking {
        val service=SessionOverviewService(contextChat(onSummary={raw->val input=Json.parseToJsonElement(raw).jsonObject
            val first=input.getValue("chronologicalExcerpts").jsonArray.first().jsonObject
            buildJsonObject{put("summaryZh","用户讨论了兄弟住在京都，以及拜访的话题。")
                put("anchors",buildJsonArray{add(buildJsonObject{put("messageId",first.getValue("messageId"));put("quote",first.getValue("text"))})})}.toString()
        }),model={"test"})
        val result=service.generate(session());assertEquals(2,result.sampledMessages);assertEquals(2,result.totalMessages);result.validate(session())
        val invalid=SessionOverviewService(contextChat(onSummary={"{\"summaryZh\":\"摘要\",\"anchors\":[{\"messageId\":\"u\",\"quote\":\"Invented\"}]}"}),model={"test"})
        assertTrue(runCatching{invalid.generate(session())}.isFailure)
    }
    @Test fun detailsAlwaysHaveASummaryAndNeverPretendExtractsAreAFullAiSummary() {
        val s=session();val original=SessionDetails.summary(s,null);assertEquals("原话概览",original.heading);assertTrue(original.text.contains("Kyoto"))
        val sources=ContextHistory.sources(s.bubbles);val note=contextNote(sources)
        val withNotes=s.copy(contextArchive=ChatContextArchive("eloise",s.sessionId,listOf(note)))
        assertEquals("已有上下文摘要",SessionDetails.summary(withNotes,null).heading)
        assertEquals("AI 中文摘要",SessionDetails.summary(s,overview(s)).heading)
    }
    @Test fun cancellationRejectsLateNonCancellableNetworkResultBeforeItCanBeSaved()=runBlocking {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var result:SessionOverview?=null
        val service=SessionOverviewService(contextChat(onSummary={
            entered.complete(Unit)
            withContext(NonCancellable){release.await()}
            """{"summaryZh":"用户说兄弟住在京都。","anchors":[{"messageId":"u","quote":"My brother lives in Kyoto, not Osaka."}]}"""
        }),model={"test"})
        val job=launch{result=service.generate(session())};entered.await();job.cancel();release.complete(Unit);job.join()
        assertTrue(job.isCancelled);assertNull(result)
    }
}
