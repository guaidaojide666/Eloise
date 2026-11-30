package com.eloise.app.core.storage

import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
internal data class HistoryBackupItem(val sourceId:String,val title:String,val savedAt:Long,val chat:ChatBackupPayload,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val pinned:Boolean=false,val overview:com.eloise.app.core.context.SessionOverview?=null)
@Serializable internal data class HistoryBackupPayload(val entries:List<HistoryBackupItem>)
@Serializable internal data class HistoryBackupEnvelope(val format:String="eloise.chat-history",val version:Int=1,
    val payloadSha256:String,val payload:HistoryBackupPayload)

class PreparedHistoryBackup internal constructor(internal val folder:File,internal val payload:HistoryBackupPayload):Closeable {
    val conversationCount get()=payload.entries.size
    val messageCount get()=payload.entries.sumOf{it.chat.session.bubbles.count{b->b.text.isNotBlank()}}
    val recordingCount get()=payload.entries.flatMap{it.chat.recordings}.map{it.path}.distinct().size
    val missingRecordings get()=payload.entries.sumOf{it.chat.missingRecordings}
    internal var closed=false
    override fun close(){closed=true;folder.deleteRecursively()}
}

/** History only. Portable snapshots share one checked audio set; imports add one atomic batch. */
class ChatHistoryBackupRepository(private val history:ChatHistoryRepository,private val chats:ChatBackupRepository,
    private val appFiles:File,private val previews:File) {
    private val mutex=Mutex()
    private var recovered=false
    private fun recover(){if(recovered)return
        previews.listFiles().orEmpty().filter{it.isDirectory && (it.name.startsWith("preview-") || it.name.startsWith("export-")) && it.canonicalFile.parentFile==previews.canonicalFile}
            .forEach{check(it.deleteRecursively())}
        val imports=File(appFiles,"utterance_recordings/history_imports")
        imports.listFiles().orEmpty().filter{it.isDirectory && it.name.startsWith(".pending-") && it.canonicalFile.parentFile==imports.canonicalFile}
            .forEach{check(it.deleteRecursively())}
        recovered=true
    }
    suspend fun pruneAbandonedPreviews()=withContext(Dispatchers.IO){mutex.withLock{recover()}}
    private fun digest(payload:HistoryBackupPayload)=Hashing.sha256Hex(EloiseJson.instance.encodeToString(payload))
    private fun identity(chat:ChatBackupPayload)=Hashing.sha256Hex(EloiseJson.instance.encodeToString(chat))
    private fun recordings(payload:HistoryBackupPayload)=payload.entries.flatMap{it.chat.recordings}.distinctBy{it.path}
    private fun validate(payload:HistoryBackupPayload) {
        require(payload.entries.size in 1..100 && payload.entries.map{it.sourceId}.distinct().size==payload.entries.size){"历史备份的对话数量无效"}
        payload.entries.forEach{item->
            require(ID.matches(item.sourceId) && item.title.isNotBlank() && item.title.length<=80 && item.savedAt>0){"历史备份的标题或标识无效"}
            chats.validate(item.chat)
            item.overview?.validate(item.chat.session)
        }
        val all=payload.entries.flatMap{it.chat.recordings}
        require(all.groupBy{it.path}.values.all{group->group.distinct().size==1}){"历史备份的共享原声清单冲突"}
        val unique=recordings(payload)
        require(unique.size<=ChatBackupRepository.MAX_AUDIO_FILES && unique.sumOf{it.bytes}<=ChatBackupRepository.MAX_TOTAL_BYTES){"历史备份超过原声上限"}
    }
    suspend fun export(output:OutputStream)=withContext(Dispatchers.IO){mutex.withLock {
        recover()
        val snapshots=history.snapshotsForBackup()
        require(snapshots.isNotEmpty()){"还没有可导出的历史对话"}
        check(previews.isDirectory || previews.mkdirs())
        val staged=Files.createTempDirectory(previews.toPath(),"export-").toFile()
        try {
            var total=0L;val audio=linkedMapOf<String,ChatBackupAudio>()
            val items=snapshots.map{snapshot->
                currentCoroutineContext().ensureActive()
                val chat=chats.portable(snapshot.session,staged)
                chat.recordings.forEach{if(audio.putIfAbsent(it.path,it)==null)total+=it.bytes}
                require(total<=ChatBackupRepository.MAX_TOTAL_BYTES && audio.size<=ChatBackupRepository.MAX_AUDIO_FILES){"历史备份超过原声上限"}
                HistoryBackupItem(snapshot.sourceId,snapshot.title,snapshot.savedAt,chat,snapshot.pinned,snapshot.overview)
            }
            val payload=HistoryBackupPayload(items);validate(payload)
            val manifest=EloiseJson.instance.encodeToString(HistoryBackupEnvelope(payloadSha256=digest(payload),payload=payload)).toByteArray(Charsets.UTF_8)
            require(manifest.size<=ChatBackupRepository.MAX_MANIFEST_BYTES && total+manifest.size<=ChatBackupRepository.MAX_TOTAL_BYTES){"历史备份超过大小上限"}
            ZipOutputStream(output).use{zip->
                zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest);zip.closeEntry()
                audio.values.forEach{entry->currentCoroutineContext().ensureActive()
                    zip.putNextEntry(ZipEntry(entry.path));File(staged,entry.sha256).inputStream().use{it.copyTo(zip)};zip.closeEntry()}
            }
        }finally{staged.deleteRecursively()}
    }}
    suspend fun prepare(input:InputStream):PreparedHistoryBackup=withContext(Dispatchers.IO){mutex.withLock {
        recover();check(previews.isDirectory || previews.mkdirs())
        val folder=Files.createTempDirectory(previews.toPath(),"preview-").toFile()
        try {
            val entries=linkedMapOf<String,File>();var total=0L
            ZipInputStream(input).use{zip->while(true){
                currentCoroutineContext().ensureActive();val entry=zip.nextEntry ?: break
                require(!entry.isDirectory && (entry.name=="manifest.json" || AUDIO.matches(entry.name))){"历史备份包含无效路径"}
                require(entry.name !in entries && entries.size<=ChatBackupRepository.MAX_AUDIO_FILES){"历史备份包含重复或过多文件"}
                val file=File(folder,entries.size.toString())
                val limit=if(entry.name=="manifest.json")ChatBackupRepository.MAX_MANIFEST_BYTES else ChatBackupRepository.MAX_AUDIO_BYTES
                file.outputStream().use{out->val buffer=ByteArray(8192);var size=0L
                    while(true){currentCoroutineContext().ensureActive();val n=zip.read(buffer);if(n<0)break
                        size+=n;total+=n;require(size<=limit && total<=ChatBackupRepository.MAX_TOTAL_BYTES){"历史备份超过大小上限"};out.write(buffer,0,n)}}
                entries[entry.name]=file;zip.closeEntry()
            }}
            val manifest=requireNotNull(entries.remove("manifest.json")){"历史备份缺少清单"}
            val envelope=EloiseJson.instance.decodeFromString<HistoryBackupEnvelope>(manifest.readText(Charsets.UTF_8))
            require(envelope.format=="eloise.chat-history" && envelope.version==1){"不支持的历史备份格式"}
            require(envelope.payloadSha256==digest(envelope.payload)){"历史备份清单校验失败"}
            val payload=envelope.payload;validate(payload)
            val audio=recordings(payload)
            require(entries.keys==audio.map{it.path}.toSet()){"历史原声不完整"}
            audio.forEach{entry->val file=entries.getValue(entry.path);val bytes=file.readBytes()
                require(file.length()==entry.bytes && Hashing.sha256Hex(bytes)==entry.sha256){"历史原声校验失败"};chats.checkAudio(bytes)
                check(file.renameTo(File(folder,entry.sha256)))}
            PreparedHistoryBackup(folder,payload)
        }catch(t:Throwable){folder.deleteRecursively();throw t}
    }}
    suspend fun restore(preview:PreparedHistoryBackup):HistoryMergeResult=withContext(Dispatchers.IO){mutex.withLock {
        require(!preview.closed && preview.folder.canonicalFile.parentFile==previews.canonicalFile && preview.folder.isDirectory){"导入预览已失效，请重新选择备份"}
        validate(preview.payload)
        val imports=File(appFiles,"utterance_recordings/history_imports")
        check(imports.isDirectory || imports.mkdirs())
        val pending=Files.createTempDirectory(imports.toPath(),".pending-").toFile()
        val target=File(imports,UUID.randomUUID().toString());var committed=false
        try {
            recordings(preview.payload).forEach{entry->
                currentCoroutineContext().ensureActive()
                val source=File(preview.folder,entry.sha256)
                require(source.canonicalFile.parentFile==preview.folder.canonicalFile && source.length()<=ChatBackupRepository.MAX_AUDIO_BYTES)
                val bytes=source.readBytes()
                require(bytes.size.toLong()==entry.bytes && Hashing.sha256Hex(bytes)==entry.sha256){"预览原声已变化，请重新导入"};chats.checkAudio(bytes)
                FileOutputStream(File(pending,entry.sha256+".wav")).use{it.write(bytes);it.fd.sync()}
            }
            val incoming=preview.payload.entries.map{item->ImportedChatHistory(item.sourceId,item.title,item.savedAt,identity(item.chat),
                item.chat.session.copy(bubbles=item.chat.session.bubbles.map{bubble->bubble.copy(
                    localUserAudioPath=bubble.localUserAudioPath?.let{File(target,it.substringAfter('/')).absolutePath})}),item.pinned,item.overview)}
            currentCoroutineContext().ensureActive()
            // Once audio is published, finish the additive metadata transaction even if the screen closes.
            withContext(NonCancellable){
                Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
                try{val result=history.merge(incoming);committed=result.added>0;result}
                finally{if(!committed)target.deleteRecursively()}
            }
        }finally{pending.deleteRecursively();if(!committed)target.deleteRecursively()}
    }}
    companion object {
        private val ID=Regex("[a-f0-9]{64}")
        private val AUDIO=Regex("audio/[a-f0-9]{64}[.]wav")
    }
}
