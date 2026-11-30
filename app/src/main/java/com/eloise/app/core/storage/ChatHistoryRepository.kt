package com.eloise.app.core.storage

import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import com.eloise.app.core.context.*

@Serializable private data class ChatHistoryFile(val version:Int=1,val id:String,val title:String,val savedAt:Long,val session:JsonObject,val backupIdentity:String?=null,
    val pinned:Boolean=false,val overview:SessionOverview?=null)
@Serializable private data class DeletedConversations(val version:Int=1,val snapshots:Map<String,String?> = emptyMap())
data class ChatHistoryEntry(val id:String,val title:String,val savedAt:Long,val messageCount:Int,val unavailable:Boolean=false,
    val sessionId:String?=null,val preview:String="",val summaryPreview:String="",val pinned:Boolean=false)
data class ChatHistorySnapshot(val sourceId:String,val title:String,val savedAt:Long,val session:SavedChatSession,val pinned:Boolean=false,val overview:SessionOverview?=null)
data class ImportedChatHistory(val sourceId:String,val title:String,val savedAt:Long,val identity:String,val session:SavedChatSession,val pinned:Boolean=false,val overview:SessionOverview?=null)
data class ChatHistoryDetails(val entry:ChatHistoryEntry,val session:SavedChatSession,val overview:SessionOverview?)
data class ConversationGroup(val latest:ChatHistoryEntry,val versions:List<ChatHistoryEntry>)
fun groupConversations(entries:List<ChatHistoryEntry>):List<ConversationGroup> = entries.groupBy{it.sessionId ?: "unavailable:${it.id}"}.values.map{versions->
    val sorted=versions.sortedWith(compareByDescending<ChatHistoryEntry>{it.savedAt}.thenByDescending{it.messageCount}.thenBy{it.id})
    ConversationGroup(sorted.first(),sorted)
}.sortedWith(compareByDescending<ConversationGroup>{it.latest.pinned}.thenByDescending{it.latest.savedAt}.thenBy{it.latest.id})
data class HistoryMergeResult(val added:Int,val skipped:Int)

/** Immutable conversation checkpoints; rename changes metadata only, delete never removes shared recordings. */
class ChatHistoryRepository(
    directory:File,private val recordingRoots:List<File>,
    private val dispatcher:CoroutineDispatcher=Dispatchers.IO,private val now:()->Long=System::currentTimeMillis,
    private val maxEntries:Int=100,private val maxTotalBytes:Long=128L*1024*1024,
    private val companionId:String?=null,private val ready:suspend()->Unit={},private val directoryProvider:(()->File)?=null
) {
    private val directory:File get()=directoryProvider?.invoke() ?: baseDirectory
    private val baseDirectory=directory
    private fun owned(s:SavedChatSession):SavedChatSession { require(companionId==null || s.companionId==null || s.companionId==companionId){"历史属于其他角色"};return if(companionId==null)s else s.copy(companionId=companionId) }
    private fun disk(s:SavedChatSession)=owned(s).let{if(companionId==null)it else it.copy(companionId=null)}
    private val mutex=Mutex()
    private fun deletedGroups():DeletedConversations {
        val source=File(directory,"deleted-conversations.json");if(!source.exists())return DeletedConversations()
        require(source.isFile && source.length()<=2*1024*1024){"会话删除记录不可用，原资料已保留"}
        return EloiseJson.instance.decodeFromString<DeletedConversations>(source.readText(Charsets.UTF_8)).also{ledger->
            require(ledger.version==1 && ledger.snapshots.size<=10_000 && ledger.snapshots.all{(id,identity)->ID.matches(id) && (identity==null || ID.matches(identity))})
        }
    }
    private fun file(id:String):File {require(ID.matches(id)){"历史标识无效"};return files().firstOrNull{it.name=="$id.json"} ?: File(directory,"$id.json")}
    private fun tombstone(id:String):File {require(ID.matches(id));return File(directory,"$id.deleted")}
    private fun batches()=directory.listFiles().orEmpty().filter{it.isDirectory && BATCH.matches(it.name) && it.canonicalFile.parentFile==directory.canonicalFile}
    private fun files()=(listOf(directory)+batches()).flatMap{parent->parent.listFiles().orEmpty().filter{
        it.isFile && it.name.matches(Regex("[a-f0-9]{64}[.]json")) && it.canonicalFile.parentFile==parent.canonicalFile}}
    private fun recover() {
        directory.listFiles().orEmpty().filter{it.isFile && it.name.startsWith(".pending-") && it.canonicalFile.parentFile==directory.canonicalFile}
            .forEach{check(it.delete())}
        directory.listFiles().orEmpty().filter{it.isDirectory && it.name.startsWith(".pending-import-") && it.canonicalFile.parentFile==directory.canonicalFile}
            .forEach{check(it.deleteRecursively())}
        val deleted=deletedGroups().snapshots.keys
        files().filter{tombstone(it.name.removeSuffix(".json")).exists() || it.name.removeSuffix(".json") in deleted}.forEach{check(it.delete())}
        batches().filter{it.listFiles()?.isEmpty()==true}.forEach{check(it.delete())}
    }
    private fun read(id:String):ChatHistoryFile {
        val source=file(id)
        require(!tombstone(id).exists() && id !in deletedGroups().snapshots && source.isFile && source.length()<=MAX_FILE_BYTES &&
            source.canonicalFile.parentFile in (listOf(directory)+batches()).map{it.canonicalFile}){"历史对话不可用"}
        val stored=EloiseJson.instance.decodeFromString<ChatHistoryFile>(source.readText(Charsets.UTF_8))
        require(stored.version==1 && stored.id==id && stored.title.isNotBlank() && stored.title.length<=80 && stored.savedAt>0){"历史对话格式无效"}
        require(stored.backupIdentity==null || ID.matches(stored.backupIdentity)){"历史备份标识无效"}
        val payload=stored.session.toString()
        require(payload.toByteArray(Charsets.UTF_8).size<=ChatSessionStore.MAX_BYTES){"历史对话超过当前聊天大小上限"}
        require(Hashing.sha256Hex(payload)==id){"历史对话校验失败"}
        val session=EloiseJson.instance.decodeFromJsonElement<SavedChatSession>(stored.session).validate()
        stored.overview?.validate(session)
        return stored
    }
    private fun entry(stored:ChatHistoryFile,session:SavedChatSession):ChatHistoryEntry {
        val sources=ContextHistory.sources(session.bubbles)
        val summary=SessionDetails.summary(session,stored.overview)
        return ChatHistoryEntry(stored.id,stored.title,stored.savedAt,session.bubbles.count{it.text.isNotBlank()},
            sessionId=session.sessionId,preview=sources.lastOrNull()?.text.orEmpty().take(160),summaryPreview=summary.text.take(200),pinned=stored.pinned)
    }
    private suspend fun write(target:File,bytes:ByteArray) {
        require(bytes.size<=MAX_FILE_BYTES){"单段历史对话过大"}
        check(directory.isDirectory || directory.mkdirs())
        val pending=File.createTempFile(".pending-",".tmp",directory)
        try {
            FileOutputStream(pending).use{it.write(bytes);it.fd.sync()};currentCoroutineContext().ensureActive()
            Files.move(pending.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
        }finally{pending.delete()}
    }
    suspend fun list():List<ChatHistoryEntry> = withContext(dispatcher){ready();mutex.withLock {
        recover()
        files().map{source->val id=source.name.removeSuffix(".json")
            try{val stored=read(id);val session=EloiseJson.instance.decodeFromJsonElement<SavedChatSession>(stored.session)
                entry(stored,session)
            }catch(c:CancellationException){throw c}catch(_:Exception){ChatHistoryEntry(id,"无法读取的对话",source.lastModified(),0,true)}
        }.sortedWith(compareByDescending<ChatHistoryEntry>{it.savedAt}.thenBy{it.id})
    }}
    suspend fun load(id:String):SavedChatSession=withContext(dispatcher){ready();mutex.withLock {
        recover();owned(restoreChatSession(EloiseJson.instance.decodeFromJsonElement<SavedChatSession>(read(id).session),recordingRoots))
    }}
    suspend fun details(id:String):ChatHistoryDetails=withContext(dispatcher){ready();mutex.withLock{
        recover();val stored=read(id)
        val session=owned(restoreChatSession(EloiseJson.instance.decodeFromJsonElement<SavedChatSession>(stored.session),recordingRoots))
        ChatHistoryDetails(entry(stored,session),session,stored.overview)
    }}
    suspend fun snapshotsForBackup():List<ChatHistorySnapshot> = withContext(dispatcher){ready();mutex.withLock {
        recover()
        require(files().sumOf{it.length()}<=ChatBackupRepository.MAX_MANIFEST_BYTES){"历史文字超过整包备份上限，请分开管理历史记录"}
        files().map{source->val stored=read(source.name.removeSuffix(".json"))
            ChatHistorySnapshot(stored.id,stored.title,stored.savedAt,
                owned(restoreChatSession(EloiseJson.instance.decodeFromJsonElement<SavedChatSession>(stored.session),recordingRoots)),stored.pinned,stored.overview)
        }.sortedByDescending{it.savedAt}
    }}
    /** Publish the whole additive batch with one directory rename; existing snapshots are never replaced. */
    suspend fun merge(incoming:List<ImportedChatHistory>):HistoryMergeResult=withContext(dispatcher){ready();mutex.withLock {
        recover();require(incoming.size<=100)
        val existing=files()
        val ids=existing.map{it.name.removeSuffix(".json")}.toMutableSet()
        val identities=existing.mapNotNull{source->try{read(source.name.removeSuffix(".json")).backupIdentity}
            catch(c:CancellationException){throw c}catch(_:Exception){null}}.toMutableSet()
        val deletedIdentities=directory.listFiles().orEmpty().filter{it.isFile && it.name.matches(Regex("[a-f0-9]{64}[.]deleted")) &&
            it.canonicalFile.parentFile==directory.canonicalFile && it.length()==64L}.mapNotNull{
                it.readText(Charsets.UTF_8).takeIf(ID::matches)}.toSet()+deletedGroups().snapshots.values.filterNotNull()
        val deletedIds=deletedGroups().snapshots.keys
        val staged=linkedMapOf<String,ByteArray>()
        incoming.forEach{item->
            currentCoroutineContext().ensureActive()
            require(ID.matches(item.sourceId) && ID.matches(item.identity) && item.title.isNotBlank() && item.title.length<=80 && item.savedAt>0)
            val normalized=disk(restoreChatSession(item.session,recordingRoots))
            item.overview?.validate(normalized)
            require(normalized.bubbles.any{it.text.isNotBlank()})
            val payload=EloiseJson.instance.encodeToJsonElement(normalized).jsonObject
            require(payload.toString().toByteArray(Charsets.UTF_8).size<=ChatSessionStore.MAX_BYTES)
            val id=Hashing.sha256Hex(payload.toString())
            if(item.sourceId !in ids && id !in ids && item.identity !in identities && item.identity !in deletedIdentities &&
                id !in deletedIds && item.sourceId !in deletedIds && !tombstone(id).exists() && !tombstone(item.sourceId).exists()) {
                val bytes=EloiseJson.instance.encodeToString(ChatHistoryFile(id=id,title=item.title,savedAt=item.savedAt,session=payload,backupIdentity=item.identity,pinned=item.pinned,overview=item.overview)).toByteArray(Charsets.UTF_8)
                require(bytes.size<=MAX_FILE_BYTES)
                staged[id]=bytes;ids+=id;ids+=item.sourceId;identities+=item.identity
            }
        }
        require(existing.size+staged.size<=maxEntries && existing.sumOf{it.length()}+staged.values.sumOf{it.size.toLong()}<=maxTotalBytes){"聊天历史已达保存上限，请先删除不需要的历史记录"}
        if(staged.isEmpty())return@withLock HistoryMergeResult(0,incoming.size)
        check(directory.isDirectory || directory.mkdirs())
        val pending=Files.createTempDirectory(directory.toPath(),".pending-import-").toFile()
        val target=File(directory,"batch-"+java.util.UUID.randomUUID().toString().replace("-",""))
        try {
            staged.forEach{(id,bytes)->currentCoroutineContext().ensureActive()
                FileOutputStream(File(pending,"$id.json")).use{it.write(bytes);it.fd.sync()}}
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable){Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)}
            HistoryMergeResult(staged.size,incoming.size-staged.size)
        }finally{pending.deleteRecursively()}
    }}
    /** Identical checkpoints deduplicate; a deleted checkpoint stays deleted when automatically saved again. */
    suspend fun archive(session:SavedChatSession,restoreDeleted:Boolean=false):String?=withContext(dispatcher){ready();mutex.withLock {
        recover();session.validate()
        if(session.bubbles.none{it.text.isNotBlank()})return@withLock null
        val normalized=disk(restoreChatSession(session,recordingRoots))
        val payload=EloiseJson.instance.encodeToJsonElement(normalized).jsonObject
        val canonical=payload.toString()
        require(canonical.toByteArray(Charsets.UTF_8).size<=ChatSessionStore.MAX_BYTES){"当前对话超过历史保存大小上限"}
        val id=Hashing.sha256Hex(canonical)
        val deleted=tombstone(id)
        val ledger=deletedGroups()
        if((deleted.exists() || id in ledger.snapshots) && !restoreDeleted)return@withLock null
        val target=file(id)
        if(target.exists()){read(id);return@withLock id}
        val first=normalized.bubbles.firstOrNull{it.role==ChatRole.USER && it.text.isNotBlank()}
            ?: normalized.bubbles.first{it.text.isNotBlank()}
        val existing=files()
        val previous=existing.mapNotNull{file->runCatching{read(file.name.removeSuffix(".json"))}.getOrNull()}
            .filter{it.session["sessionId"]?.jsonPrimitive?.content==session.sessionId}.maxWithOrNull(compareBy<ChatHistoryFile>{it.savedAt}
                .thenBy{stored->stored.session["bubbles"]?.jsonArray?.count{it.jsonObject["text"]?.jsonPrimitive?.content?.isNotBlank()==true} ?: 0}
                .thenByDescending{it.id})
        val title=previous?.title ?: first.text.trim().replace(Regex("\\s+")," ").take(40)
        val overview=previous?.overview?.takeIf{runCatching{it.validate(normalized)}.isSuccess}
        val bytes=EloiseJson.instance.encodeToString(ChatHistoryFile(id=id,title=title,savedAt=now().coerceAtLeast(1),session=payload,
            pinned=previous?.pinned ?: false,overview=overview)).toByteArray(Charsets.UTF_8)
        require(existing.size<maxEntries && existing.sumOf{it.length()}+bytes.size<=maxTotalBytes){"聊天历史已达保存上限，请先删除不需要的历史记录"}
        if(deleted.exists() || id in ledger.snapshots)withContext(NonCancellable){
            write(target,bytes)
            if(id in ledger.snapshots)write(File(directory,"deleted-conversations.json"),EloiseJson.instance.encodeToString(ledger.copy(snapshots=ledger.snapshots-id)).toByteArray(Charsets.UTF_8))
            check(!deleted.exists() || deleted.delete()){"未能恢复历史记录，请重试"}
        }
        else write(target,bytes)
        id
    }}
    suspend fun rename(id:String,title:String)=withContext(dispatcher){ready();mutex.withLock {
        recover();val clean=title.trim();require(clean.isNotEmpty() && clean.length<=80){"标题需为 1–80 字"}
        val stored=read(id)
        val bytes=EloiseJson.instance.encodeToString(stored.copy(title=clean)).toByteArray(Charsets.UTF_8)
        require(files().sumOf{it.length()}-file(id).length()+bytes.size<=maxTotalBytes){"聊天历史已达保存上限"}
        write(file(id),bytes)
    }}
    suspend fun setPinned(id:String,pinned:Boolean)=withContext(dispatcher){ready();mutex.withLock{
        recover();val stored=read(id)
        val bytes=EloiseJson.instance.encodeToString(stored.copy(pinned=pinned)).toByteArray(Charsets.UTF_8)
        require(files().sumOf{it.length()}-file(id).length()+bytes.size<=maxTotalBytes){"聊天历史已达保存上限"};write(file(id),bytes)
    }}
    suspend fun saveOverview(id:String,expected:SavedChatSession,overview:SessionOverview)=withContext(dispatcher){ready();mutex.withLock{
        recover();val stored=read(id)
        val session=owned(restoreChatSession(EloiseJson.instance.decodeFromJsonElement<SavedChatSession>(stored.session),recordingRoots))
        check(session==expected){"这份保存记录已变化，请重新打开详情"};overview.validate(session)
        val bytes=EloiseJson.instance.encodeToString(stored.copy(overview=overview)).toByteArray(Charsets.UTF_8)
        require(files().sumOf{it.length()}-file(id).length()+bytes.size<=maxTotalBytes){"聊天历史已达保存上限"};write(file(id),bytes)
    }}
    /** One atomic deletion ledger hides the entire selected group before physical cleanup. */
    suspend fun deleteConversation(sessionId:String,expectedIds:Set<String>)=withContext(dispatcher){ready();mutex.withLock{
        recover();require(expectedIds.isNotEmpty() && expectedIds.all(ID::matches))
        val group=files().mapNotNull{file->runCatching{read(file.name.removeSuffix(".json"))}.getOrNull()}
            .filter{it.session["sessionId"]?.jsonPrimitive?.content==sessionId}
        check(group.map{it.id}.toSet()==expectedIds){"会话的保存版本已变化，请重新确认删除"}
        val before=deletedGroups();val next=before.copy(snapshots=before.snapshots+group.associate{it.id to it.backupIdentity})
        require(next.snapshots.size<=10_000){"会话删除记录已达上限"}
        val bytes=EloiseJson.instance.encodeToString(next).toByteArray(Charsets.UTF_8);require(bytes.size<=2*1024*1024)
        withContext(NonCancellable){write(File(directory,"deleted-conversations.json"),bytes)}
        group.forEach{runCatching{file(it.id).delete()}}
    }}
    suspend fun delete(id:String)=withContext(dispatcher){ready();mutex.withLock {
        recover();val target=file(id)
        require(target.isFile){"历史记录已不存在"}
        val stored=try{read(id)}catch(c:CancellationException){throw c}catch(_:Exception){null}
        withContext(NonCancellable){
            if(stored!=null)write(tombstone(id),stored.backupIdentity?.toByteArray(Charsets.UTF_8) ?: ByteArray(0))
            check(target.delete()){"未能删除历史文件，请重试"}
        }
    }}
    companion object {
        private val ID=Regex("[a-f0-9]{64}")
        private val BATCH=Regex("batch-[a-f0-9]{32}")
        private const val MAX_FILE_BYTES=34L*1024*1024
    }
}
