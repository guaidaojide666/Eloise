package com.eloise.app.core.learning

import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.character.CompanionProfile
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import com.eloise.app.core.storage.*
import java.io.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable internal data class LessonProgressPayload(val companionId:String,val lesson:ActiveLesson,val chatSha256:String,
    val companionName:String?=null)
@Serializable internal data class LessonProgressEnvelope(val format:String="eloise.lesson-progress",val version:Int=1,
    val payloadSha256:String,val payload:LessonProgressPayload)

class PreparedLessonProgress internal constructor(internal val folder:File,internal val payload:LessonProgressPayload,
    internal val chat:PreparedChatBackup,internal val targetCompanionId:String,val targetCompanionName:String):Closeable {
    val title get()=payload.lesson.plan.title
    val level get()=payload.lesson.plan.level
    val turnCount get()=payload.lesson.turns.size
    val recordingCount get()=chat.recordingCount
    val missingRecordings get()=chat.missingRecordings
    val sourceCompanionName get()=payload.companionName
        ?: CompanionProfile.entries.firstOrNull{it.id==payload.companionId}?.displayName ?: "自定义角色（旧备份）"
    val requiresRoleReassignment get()=payload.companionId!=targetCompanionId
    internal var closed=false
    override fun close(){closed=true;chat.close();folder.deleteRecursively()}
}

/** A course manifest plus the existing checked chat/audio archive; preview never writes user progress. */
class LessonProgressBackupRepository(private val files:File,private val cache:File,
    private val controller:GuidedLessonController,private val owner:()->String,
    private val companionName:(String)->String?={id->CompanionProfile.entries.firstOrNull{it.id==id}?.displayName},
    private val commit:suspend(String,ActiveLesson?,ActiveLesson)->Unit) {
    private val mutex=Mutex()
    private var recovered=false
    private val chats=ChatBackupRepository(files,File(cache,"chat"),"lesson_imports")
    private fun temporary(prefix:String):File {check(cache.isDirectory || cache.mkdirs());return Files.createTempDirectory(cache.toPath(),prefix).toFile()}

    suspend fun export(output:OutputStream)=withContext(Dispatchers.IO){mutex.withLock {
        recover()
        val companion=owner();val lesson=controller.progressSnapshot()
        check(companion==owner()){"角色已变化，请重新导出"}
        val folder=temporary("export-")
        try {
            val audio=File(folder,"conversation.zip")
            audio.outputStream().use{chats.export(transcript(lesson,companion,true),it)}
            val portable=withoutAudioPaths(lesson)
            val payload=LessonProgressPayload(companion,portable,digestFile(audio),currentName(companion))
            validate(payload)
            val manifest=EloiseJson.instance.encodeToString(LessonProgressEnvelope(payloadSha256=digest(payload),payload=payload)).toByteArray(Charsets.UTF_8)
            require(manifest.size<=LessonCheckpointStore.MAX_BYTES && audio.length()+manifest.size<=MAX_BYTES){"课程进度备份超过大小限制"}
            ZipOutputStream(output).use{zip->
                zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest);zip.closeEntry()
                zip.putNextEntry(ZipEntry("conversation.zip"));audio.inputStream().use{input->val buffer=ByteArray(8192)
                    while(true){currentCoroutineContext().ensureActive();val n=input.read(buffer);if(n<0)break;zip.write(buffer,0,n)}
                };zip.closeEntry()
            }
        }finally{folder.deleteRecursively()}
    }}

    suspend fun prepare(input:InputStream):PreparedLessonProgress=withContext(Dispatchers.IO){mutex.withLock {
        recover()
        val folder=temporary("preview-");var prepared:PreparedChatBackup?=null
        try {
            val seen=mutableSetOf<String>();var total=0L
            ZipInputStream(input).use{zip->while(true){
                currentCoroutineContext().ensureActive();val entry=zip.nextEntry ?: break
                require(!entry.isDirectory && entry.name in setOf("manifest.json","conversation.zip") && seen.add(entry.name)){"课程进度备份包含无效或重复文件"}
                val limit=if(entry.name=="manifest.json")LessonCheckpointStore.MAX_BYTES else ChatBackupRepository.MAX_TOTAL_BYTES
                File(folder,entry.name).outputStream().use{output->val buffer=ByteArray(8192);var size=0L
                    while(true){currentCoroutineContext().ensureActive();val n=zip.read(buffer);if(n<0)break
                        size+=n;total+=n;require(size<=limit && total<=MAX_BYTES){"课程进度备份超过大小限制"};output.write(buffer,0,n)}
                };zip.closeEntry()
            }}
            require(seen==setOf("manifest.json","conversation.zip")){"课程进度备份不完整"}
            val envelope=EloiseJson.instance.decodeFromString<LessonProgressEnvelope>(File(folder,"manifest.json").readText(Charsets.UTF_8))
            require(envelope.format=="eloise.lesson-progress" && envelope.version==1 && envelope.payloadSha256==digest(envelope.payload)){"课程进度清单校验失败"}
            val payload=envelope.payload;validate(payload)
            val target=owner();val targetName=currentName(target)
            require(payload.companionId==target || (isCustom(payload.companionId) && isCustom(target))){
                "该课程属于其他角色；内置角色须切换到原角色，自定义角色进度只能转入自定义角色"
            }
            val audio=File(folder,"conversation.zip")
            require(digestFile(audio)==payload.chatSha256){"课程原声备份校验失败"}
            val chat=audio.inputStream().use{chats.prepare(it)}.also{prepared=it}
            validateTranscript(payload,chat.payload.session)
            check(target==owner()){"角色已变化，请重新导入"}
            PreparedLessonProgress(folder,payload,chat,target,targetName).also{prepared=null}
        }catch(t:Throwable){prepared?.close();folder.deleteRecursively();throw t}
    }}

    suspend fun restore(preview:PreparedLessonProgress,expected:ActiveLesson?,confirmRoleReassignment:Boolean=false)=withContext(Dispatchers.IO){mutex.withLock {
        recover()
        require(!preview.closed && preview.folder.canonicalFile.parentFile==cache.canonicalFile && preview.folder.isDirectory){"课程进度预览已失效，请重新选择文件"}
        validate(preview.payload);validateTranscript(preview.payload,preview.chat.payload.session)
        check(preview.targetCompanionId==owner()){"角色已变化，请重新导入"}
        currentName(preview.targetCompanionId)
        require(!preview.requiresRoleReassignment || (confirmRoleReassignment && isCustom(preview.payload.companionId) && isCustom(preview.targetCompanionId))){
            "请先确认将这份课程转入当前自定义角色"
        }
        val newId=UUID.randomUUID().toString();val newSession=UUID.randomUUID().toString()
        chats.restore(preview.chat){session->
            check(preview.targetCompanionId==owner()){"角色已变化，请重新导入"}
            val users=session.bubbles.filter{it.role==ChatRole.USER}.associateBy{it.id}
            val turns=preview.payload.lesson.turns.mapIndexed{index,turn->
                val bubble=users.getValue(turn.id)
                val relative=bubble.localUserAudioPath?.let{File(it).relativeTo(files).invariantSeparatorsPath}
                    ?: if(bubble.audioUnavailable)"utterance_recordings/lesson_missing/$newId/$index.wav" else null
                turn.copy(audioRelativePath=relative)
            }
            val incoming=preview.payload.lesson.copy(id=newId,sessionId=newSession,turns=turns,error=null,
                report=preview.payload.lesson.report?.copy(id=newId,turns=turns))
            LessonCheckpointStore.validate(incoming)
            commit(preview.targetCompanionId,expected,incoming)
        }
    }}

    private suspend fun recover(){if(recovered)return
        cache.listFiles().orEmpty().filter{it.isDirectory && (it.name.startsWith("preview-") || it.name.startsWith("export-"))}
            .forEach{check(it.canonicalFile.parentFile==cache.canonicalFile);it.deleteRecursively()}
        chats.pruneAbandonedPreviews()
        recovered=true
    }
    suspend fun pruneAbandonedPreviews()=withContext(Dispatchers.IO){mutex.withLock{recover()}}

    private fun withoutAudioPaths(lesson:ActiveLesson):ActiveLesson {
        val turns=lesson.turns.map{it.copy(audioRelativePath=null)}
        return lesson.copy(turns=turns,error=null,report=lesson.report?.copy(turns=turns))
    }
    private fun transcript(lesson:ActiveLesson,companion:String,localAudio:Boolean):SavedChatSession {
        val bubbles=listOf(ConversationBubble("lesson-progress-header",ChatRole.ASSISTANT,lesson.plan.title))+lesson.turns.flatMap{turn->
            val audio=if(localAudio)controller.recording(turn.audioRelativePath)?.absolutePath else null
            listOfNotNull(ConversationBubble(turn.id,ChatRole.USER,turn.text,localUserAudioPath=audio,
                audioUnavailable=localAudio && turn.audioRelativePath!=null && audio==null,
                pronunciation=turn.pronunciation,pronunciationReference=turn.pronunciationReference,assistedRead=turn.assisted),
                turn.reply.takeIf{it.isNotBlank()}?.let{ConversationBubble("progress-reply-${turn.id}",ChatRole.ASSISTANT,it,replyInterrupted=turn.replyIssue!=null)})
        }
        return SavedChatSession(sessionId=lesson.sessionId,bubbles=bubbles,companionId=companion).validate()
    }
    private fun validateTranscript(payload:LessonProgressPayload,session:SavedChatSession) {
        val clean=session.copy(bubbles=session.bubbles.map{it.copy(localUserAudioPath=null,audioUnavailable=false)})
        require(clean==transcript(payload.lesson,payload.companionId,false)){"课程文字与原声清单不一致"}
    }
    private fun validate(payload:LessonProgressPayload) {
        require(payload.companionId.isNotBlank() && payload.companionId.length<=200 && Regex("[a-f0-9]{64}").matches(payload.chatSha256))
        require(payload.companionName==null || (payload.companionName.isNotBlank() && payload.companionName.length<=60)){"课程来源角色名称无效"}
        LessonCheckpointStore.validate(payload.lesson)
        require(payload.lesson.phase!=LessonPhase.FINISHED && payload.lesson.turns.all{it.audioRelativePath==null} && payload.lesson.report?.turns.orEmpty().all{it.audioRelativePath==null}){"课程进度内容无效"}
    }
    private fun currentName(id:String):String = requireNotNull(companionName(id)){"当前角色已不可用，请重新选择角色"}.also{
        require(it.isNotBlank() && it.length<=60){"当前角色名称无效"}
    }
    private fun isCustom(id:String)=id.startsWith("custom_") && runCatching{
        UUID.fromString(id.removePrefix("custom_")).toString()==id.removePrefix("custom_")
    }.getOrDefault(false)
    private fun digest(payload:LessonProgressPayload)=Hashing.sha256Hex(EloiseJson.instance.encodeToString(payload))
    private suspend fun digestFile(file:File):String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val buffer=ByteArray(8192);while(true){currentCoroutineContext().ensureActive();val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    companion object { const val MAX_BYTES=ChatBackupRepository.MAX_TOTAL_BYTES+LessonCheckpointStore.MAX_BYTES }
}
