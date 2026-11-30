package com.eloise.app.core.storage

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.provider.PronunciationAssessmentResult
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

@Serializable internal data class ChatBackupAudio(val path:String,val bytes:Long,val sha256:String)
@Serializable internal data class ChatBackupPayload(val session:SavedChatSession,val recordings:List<ChatBackupAudio>,val missingRecordings:Int=0)
@Serializable internal data class ChatBackupEnvelope(val format:String="eloise.chat",val version:Int=1,
    val payloadSha256:String,val payload:ChatBackupPayload)

class PreparedChatBackup internal constructor(internal val folder:File,internal val payload:ChatBackupPayload):Closeable {
    val messageCount get()=payload.session.bubbles.count{it.text.isNotBlank()}
    val recordingCount get()=payload.recordings.size
    val recordingBytes get()=payload.recordings.sumOf{it.bytes}
    val missingRecordings get()=payload.missingRecordings
    internal var closed=false
    override fun close(){closed=true;folder.deleteRecursively()}
}

/** One portable current chat, with checked audio; previewing never changes the current session. */
class ChatBackupRepository(private val appFiles:File,private val previews:File,private val importDirectory:String="chat_imports") {
    init { require(Regex("[a-z_]{1,64}").matches(importDirectory)) }
    private val mutex=Mutex()
    private var recovered=false
    private fun recover(){if(recovered)return
        previews.listFiles().orEmpty().filter{it.isDirectory && (it.name.startsWith("preview-") || it.name.startsWith("export-")) && it.canonicalFile.parentFile==previews.canonicalFile}
            .forEach{check(it.deleteRecursively())}
        val imports=File(appFiles,"utterance_recordings/$importDirectory")
        imports.listFiles().orEmpty().filter{it.isDirectory && it.name.startsWith(".pending-") && it.canonicalFile.parentFile==imports.canonicalFile}
            .forEach{check(it.deleteRecursively())}
        recovered=true
    }
    suspend fun pruneAbandonedPreviews()=withContext(Dispatchers.IO){mutex.withLock{recover()}}

    suspend fun export(session:SavedChatSession,output:OutputStream)=withContext(Dispatchers.IO){mutex.withLock {
        recover();session.validate()
        require(session.bubbles.any{it.text.isNotBlank()}){"当前还没有聊天消息"}
        check(previews.isDirectory || previews.mkdirs())
        val staged=Files.createTempDirectory(previews.toPath(),"export-").toFile()
        try {
            val payload=portable(session,staged)
            val total=payload.recordings.sumOf{it.bytes}
            val files=payload.recordings.associate{it.path to File(staged,it.sha256)}
            val manifest=EloiseJson.instance.encodeToString(ChatBackupEnvelope(payloadSha256=digest(payload),payload=payload)).toByteArray(Charsets.UTF_8)
            require(manifest.size<=MAX_MANIFEST_BYTES && total+manifest.size<=MAX_TOTAL_BYTES){"聊天备份超过大小限制"}
            ZipOutputStream(output).use{zip->
                zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest);zip.closeEntry()
                files.forEach{(name,file)->currentCoroutineContext().ensureActive();zip.putNextEntry(ZipEntry(name));file.inputStream().use{it.copyTo(zip)};zip.closeEntry()}
            }
        }finally{staged.deleteRecursively()}
    }}

    internal suspend fun portable(session:SavedChatSession,staged:File):ChatBackupPayload {
        session.validate()
        require(session.bubbles.any{it.text.isNotBlank()}){"当前还没有聊天消息"}
        val files=linkedMapOf<String,File>();var total=0L;var missing=0
        val portable=session.copy(bubbles=session.bubbles.map{bubble->
            val path=bubble.localUserAudioPath
            val audio=path?.let{allowedRecording(it)}
            val relative=if(audio==null || !audio.isFile){if(path!=null || bubble.audioUnavailable)missing++;null} else {
                require(bubble.role==ChatRole.USER){"聊天原声引用无效"}
                val bytes=readBounded(audio.inputStream(),MAX_AUDIO_BYTES);checkAudio(bytes)
                val hash=Hashing.sha256Hex(bytes);val name="audio/$hash.wav"
                if(name !in files){total+=bytes.size;require(total<=MAX_TOTAL_BYTES && files.size<MAX_AUDIO_FILES){"聊天原声超过备份上限"}
                    files[name]=File(staged,hash).apply{writeBytes(bytes)}}
                name
            }
            bubble.copy(localUserAudioPath=relative,isStreaming=false,isAssessingPronunciation=false,
                replyInterrupted=bubble.replyInterrupted || bubble.isStreaming,
                audioUnavailable=relative==null && (path!=null || bubble.audioUnavailable))
        })
        val payload=ChatBackupPayload(portable,files.map{(path,file)->ChatBackupAudio(path,file.length(),path.substringAfter('/').removeSuffix(".wav"))},missing)
        validate(payload)
        return payload
    }

    suspend fun prepare(input:InputStream):PreparedChatBackup=withContext(Dispatchers.IO){mutex.withLock {
        recover();check(previews.isDirectory || previews.mkdirs())
        val folder=Files.createTempDirectory(previews.toPath(),"preview-").toFile()
        try {
            val entries=linkedMapOf<String,File>();var total=0L
            ZipInputStream(input).use{zip->while(true){
                currentCoroutineContext().ensureActive()
                val entry=zip.nextEntry ?: break
                require(!entry.isDirectory && (entry.name=="manifest.json" || AUDIO_PATH.matches(entry.name))){"聊天备份包含无效路径"}
                require(entry.name !in entries && entries.size<=MAX_AUDIO_FILES){"聊天备份包含重复或过多文件"}
                val file=File(folder,entries.size.toString())
                val limit=if(entry.name=="manifest.json")MAX_MANIFEST_BYTES else MAX_AUDIO_BYTES
                file.outputStream().use{out->val buffer=ByteArray(8192);var size=0L
                    while(true){currentCoroutineContext().ensureActive();val n=zip.read(buffer);if(n<0)break
                        size+=n;total+=n;require(size<=limit && total<=MAX_TOTAL_BYTES){"聊天备份超过大小限制"};out.write(buffer,0,n)}
                }
                entries[entry.name]=file;zip.closeEntry()
            }}
            val manifest=requireNotNull(entries.remove("manifest.json")){"聊天备份缺少清单"}
            val envelope=EloiseJson.instance.decodeFromString<ChatBackupEnvelope>(manifest.readText(Charsets.UTF_8))
            require(envelope.format=="eloise.chat" && envelope.version==1){"不支持的聊天备份格式"}
            require(envelope.payloadSha256==digest(envelope.payload)){"聊天备份清单校验失败"}
            val payload=envelope.payload;validate(payload)
            require(entries.keys==payload.recordings.map{it.path}.toSet()){"聊天原声不完整"}
            payload.recordings.forEach{audio->val file=entries.getValue(audio.path);val bytes=file.readBytes()
                require(file.length()==audio.bytes && Hashing.sha256Hex(bytes)==audio.sha256){"聊天原声校验失败"};checkAudio(bytes)
                check(file.renameTo(File(folder,audio.sha256)))
            }
            PreparedChatBackup(folder,payload)
        }catch(t:Throwable){folder.deleteRecursively();throw t}
    }}

    /** Copies are cancellable. Only the final directory rename + session commit finish atomically. */
    suspend fun restore(preview:PreparedChatBackup,replace:suspend(SavedChatSession)->Unit)=withContext(Dispatchers.IO){mutex.withLock {
        require(!preview.closed && preview.folder.canonicalFile.parentFile==previews.canonicalFile && preview.folder.isDirectory){"导入预览已失效，请重新选择备份"}
        validate(preview.payload)
        val imports=File(appFiles,"utterance_recordings/$importDirectory")
        check(imports.isDirectory || imports.mkdirs())
        val pending=Files.createTempDirectory(imports.toPath(),".pending-").toFile()
        val target=File(imports,UUID.randomUUID().toString());var committed=false
        try {
            preview.payload.recordings.forEach{audio->
                currentCoroutineContext().ensureActive()
                val source=File(preview.folder,audio.sha256);require(source.canonicalFile.parentFile==preview.folder.canonicalFile)
                val bytes=readBounded(source.inputStream(),MAX_AUDIO_BYTES)
                require(bytes.size.toLong()==audio.bytes && Hashing.sha256Hex(bytes)==audio.sha256){"预览原声已变化，请重新导入"};checkAudio(bytes)
                FileOutputStream(File(pending,audio.sha256+".wav")).use{out->out.write(bytes);out.fd.sync()}
            }
            val incoming=preview.payload.session.copy(bubbles=preview.payload.session.bubbles.map{bubble->
                bubble.copy(localUserAudioPath=bubble.localUserAudioPath?.let{File(target,it.substringAfter('/')).absolutePath})})
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable){
                Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
                try{replace(incoming);committed=true}finally{if(!committed)target.deleteRecursively()}
            }
        }finally{pending.deleteRecursively();if(!committed)target.deleteRecursively()}
    }}

    private fun allowedRecording(path:String):File {
        val file=File(path).canonicalFile
        require(file.extension.equals("wav",true) && listOf("utterance_recordings","practice_recordings").any{file.toPath().startsWith(File(appFiles,it).canonicalFile.toPath())}){"聊天原声不在应用录音目录内"}
        return file
    }
    private suspend fun readBounded(input:InputStream,limit:Int):ByteArray=input.use{val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
        while(true){currentCoroutineContext().ensureActive();val n=it.read(buffer);if(n<0)break
            require(out.size().toLong()+n<=limit){"单段聊天原声超过 20 MB"};out.write(buffer,0,n)};out.toByteArray()}
    internal fun checkAudio(bytes:ByteArray){val audio=WavCodec.decodePcm16(bytes)
        require(audio.format.sampleRateHz in listOf(16000,24000) && audio.format.channelCount==1 && audio.format.bitDepth==16){"聊天原声格式不受支持"}}
    private fun digest(payload:ChatBackupPayload)=Hashing.sha256Hex(EloiseJson.instance.encodeToString(payload))
    internal fun validate(payload:ChatBackupPayload) {
        val session=payload.session.validate()
        require(session.bubbles.any{it.text.isNotBlank()} && payload.missingRecordings in 0..session.bubbles.size){"聊天备份没有有效消息"}
        require(payload.missingRecordings==session.bubbles.count{it.audioUnavailable}){"缺失原声标记无效"}
        require(payload.recordings.size<=MAX_AUDIO_FILES && payload.recordings.map{it.path}.distinct().size==payload.recordings.size){"聊天原声清单无效"}
        payload.recordings.forEach{require(AUDIO_PATH.matches(it.path) && it.path=="audio/${it.sha256}.wav" && it.bytes in 45..MAX_AUDIO_BYTES.toLong()){"聊天原声清单无效"}}
        require(payload.recordings.sumOf{it.bytes}<=MAX_TOTAL_BYTES)
        val references=mutableSetOf<String>()
        session.bubbles.forEach{bubble->
            require(!bubble.isStreaming && !bubble.isAssessingPronunciation){"备份不能包含进行中的操作"}
            require((bubble.phonemes?.length ?: 0)<=100_000 && (bubble.pronunciationReference?.length ?: 0)<=100_000)
            bubble.localUserAudioPath?.let{require(bubble.role==ChatRole.USER && AUDIO_PATH.matches(it)){"聊天原声引用无效"};references+=it}
            require(!bubble.audioUnavailable || (bubble.role==ChatRole.USER && bubble.localUserAudioPath==null)){"缺失原声标记无效"}
            when(val score=bubble.pronunciation){
                is PronunciationAssessmentResult.Scored->{
                    require(score.overallAccuracy in 0..100 && (score.fluencyScore==null || score.fluencyScore in 0..100) && (score.prosodyScore==null || score.prosodyScore in 0..100))
                    require(score.wordScores.size<=2000 && score.phoneScores.size<=10000 && score.diagnoses.size<=2000 && score.modelName.length<=500)
                    require(score.wordScores.all{it.word.length<=200 && it.accuracyScore in 0..100 && it.startMs>=0 && it.endMs>=it.startMs})
                    require(score.phoneScores.all{it.word.length<=200 && it.phone.length<=200 && it.accuracyScore in 0..100 && it.startMs>=0 && it.endMs>=it.startMs})
                    require(score.diagnoses.all{it.word.length<=200 && it.expectedIpa.length<=500 && it.actualIpa.length<=500 && (it.minimalPairExample?.length ?: 0)<=1000})
                }
                is PronunciationAssessmentResult.Unavailable->require(score.reason.length<=4000)
                null->Unit
            }
        }
        require(references==payload.recordings.map{it.path}.toSet()){"聊天原声引用不完整"}
    }
    companion object {
        const val MAX_MANIFEST_BYTES=32*1024*1024
        const val MAX_AUDIO_BYTES=20*1024*1024
        const val MAX_AUDIO_FILES=1000
        const val MAX_TOTAL_BYTES=200L*1024*1024
        private val AUDIO_PATH=Regex("audio/[a-f0-9]{64}[.]wav")
    }
}
