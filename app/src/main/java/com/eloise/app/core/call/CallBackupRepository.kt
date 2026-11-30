package com.eloise.app.core.call

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import java.io.*
import java.nio.file.Files
import java.util.zip.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable internal data class CallBackupAudio(val path:String,val bytes:Long,val sha256:String)
@Serializable internal data class CallBackupPayload(val reports:List<CallReport>,val recordings:List<CallBackupAudio>)
@Serializable internal data class CallBackupEnvelope(val format:String="eloise.calls",val version:Int=1,
    val payloadSha256:String,val payload:CallBackupPayload)

class PreparedCallBackup internal constructor(internal val folder:File,internal val payload:CallBackupPayload):Closeable {
    val recordCount get()=payload.reports.size
    val recordingCount get()=payload.recordings.size
    val recordingBytes get()=payload.recordings.sumOf{it.bytes}
    val missingRecordings get()=payload.reports.sumOf{report->report.lines.count{it.audioUnavailable}}
    internal var closed=false
    override fun close(){closed=true;folder.deleteRecursively()}
}

/** Portable call-only ZIPs; previews are private, bounded, and have no effects on saved reports. */
class CallBackupRepository(private val store:CallReportStore,private val appFiles:File,private val previews:File) {
    private val mutex=Mutex()
    private var recovered=false
    private fun recover(){if(recovered)return
        previews.listFiles().orEmpty().filter{it.isDirectory && (it.name.startsWith("preview-") || it.name.startsWith("export-")) && it.canonicalFile.parentFile==previews.canonicalFile}.forEach{check(it.deleteRecursively())}
        recovered=true
    }
    suspend fun pruneAbandonedPreviews()=withContext(Dispatchers.IO){mutex.withLock {recover()}}
    suspend fun export(output:OutputStream)=withContext(Dispatchers.IO){mutex.withLock {
        recover()
        val source=store.snapshot();require(source.isNotEmpty()){"还没有通话记录"}
        require(source.size<=MAX_RECORDS){"当前版本最多整包导出 $MAX_RECORDS 条通话"}
        check(previews.isDirectory || previews.mkdirs())
        val staged=Files.createTempDirectory(previews.toPath(),"export-").toFile()
        try {
            val files=linkedMapOf<String,File>();var total=0L
            val reports=source.map { report -> report.copy(lines=report.lines.map lineMap@{ line ->
                val path=line.audioPath ?: return@lineMap line
                val file=allowedRecording(path)
                if(!file.isFile)return@lineMap line.copy(audioPath=null,audioUnavailable=true)
                require(line.role==ChatRole.USER){"通话原声引用无效"}
                val bytes=readBounded(file.inputStream(),MAX_AUDIO_BYTES)
                checkAudio(bytes)
                val hash=Hashing.sha256Hex(bytes);val relative="audio/$hash.wav"
                if(relative !in files){total+=bytes.size;require(total<=MAX_TOTAL_BYTES){"原声总计超过 200 MB"}
                    File(staged,hash).also{it.writeBytes(bytes);files[relative]=it}}
                line.copy(audioPath=relative,audioUnavailable=false)
            }) }
            val payload=CallBackupPayload(reports,files.map{(name,file)->CallBackupAudio(name,file.length(),name.substringAfter('/').removeSuffix(".wav"))})
            validate(payload)
            val envelope=CallBackupEnvelope(payloadSha256=digest(payload),payload=payload)
            val manifest=EloiseJson.instance.encodeToString(envelope).toByteArray(Charsets.UTF_8)
            require(manifest.size<=MAX_MANIFEST_BYTES){"通话文字与评分超过 8 MB"}
            require(manifest.size+total<=MAX_TOTAL_BYTES){"通话备份解压后超过 200 MB"}
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest);zip.closeEntry()
                files.forEach{(name,file)->currentCoroutineContext().ensureActive();zip.putNextEntry(ZipEntry(name));copy(file.inputStream(),zip);zip.closeEntry()}
            }
        }finally{staged.deleteRecursively()}
    }}

    suspend fun prepare(input:InputStream):PreparedCallBackup=withContext(Dispatchers.IO){mutex.withLock {
        recover()
        check(previews.isDirectory || previews.mkdirs())
        val folder=Files.createTempDirectory(previews.toPath(),"preview-").toFile()
        try {
            val entries=linkedMapOf<String,File>();var total=0L
            ZipInputStream(input).use{zip->while(true){
                currentCoroutineContext().ensureActive()
                val entry=zip.nextEntry ?: break
                require(!entry.isDirectory && (entry.name=="manifest.json" || AUDIO_PATH.matches(entry.name))){"通话备份包含无效路径"}
                require(entry.name !in entries && entries.size<=MAX_AUDIO_FILES){"通话备份包含重复或过多文件"}
                val destination=File(folder,entries.size.toString())
                val limit=if(entry.name=="manifest.json")MAX_MANIFEST_BYTES else MAX_AUDIO_BYTES
                destination.outputStream().use{out->val buffer=ByteArray(8192);var size=0L
                    while(true){currentCoroutineContext().ensureActive();val count=zip.read(buffer);if(count<0)break
                        size+=count;total+=count
                        require(size<=limit && total<=MAX_TOTAL_BYTES){"通话备份超过大小限制"};out.write(buffer,0,count)}
                }
                entries[entry.name]=destination;zip.closeEntry()
            }}
            val manifest=requireNotNull(entries.remove("manifest.json")){"通话备份缺少清单"}
            val envelope=EloiseJson.instance.decodeFromString<CallBackupEnvelope>(manifest.readText(Charsets.UTF_8))
            require(envelope.format=="eloise.calls" && envelope.version==1){"不支持的通话备份格式"}
            require(envelope.payloadSha256==digest(envelope.payload)){"通话备份清单校验失败"}
            val payload=envelope.payload;validate(payload)
            require(entries.keys==payload.recordings.map{it.path}.toSet()){"通话备份原声不完整"}
            payload.recordings.forEach{audio->val file=entries.getValue(audio.path)
                val bytes=file.readBytes()
                require(file.length()==audio.bytes && Hashing.sha256Hex(bytes)==audio.sha256){"通话原声校验失败"}
                checkAudio(bytes)
                file.renameTo(File(folder,audio.sha256)).also{check(it)}
            }
            PreparedCallBackup(folder,payload)
        }catch(t:Throwable){folder.deleteRecursively();throw t}
    }}

    suspend fun restore(preview:PreparedCallBackup):Int=withContext(Dispatchers.IO){mutex.withLock {
        require(!preview.closed && preview.folder.canonicalFile.parentFile==previews.canonicalFile && preview.folder.isDirectory){"导入预览已失效，请重新选择备份"}
        require(store.companionId==null || preview.payload.reports.all{it.companionId==null || it.companionId==store.companionId}){"备份包含其他角色的通话，请先切换角色"}
        validate(preview.payload)
        store.mergeBundle { pending,target,existing ->
            val records=preview.payload.reports.filterNot{it.id in existing}
            val used=records.flatMap{it.lines.mapNotNull{line->line.audioPath}}.toSet()
            preview.payload.recordings.filter{it.path in used}.forEach{audio ->
                currentCoroutineContext().ensureActive()
                val source=File(preview.folder,audio.sha256)
                require(source.canonicalFile.parentFile==preview.folder.canonicalFile){"预览原声路径无效"}
                val bytes=readBounded(source.inputStream(),MAX_AUDIO_BYTES)
                require(bytes.size.toLong()==audio.bytes && Hashing.sha256Hex(bytes)==audio.sha256){"预览原声已变化，请重新导入"}
                val destination=File(pending,audio.path);val parent=requireNotNull(destination.parentFile);check(parent.isDirectory || parent.mkdirs())
                FileOutputStream(destination).use{out->out.write(bytes);out.fd.sync()}
            }
            records.map{report->report.copy(lines=report.lines.map{line->line.copy(audioPath=line.audioPath?.let{File(target,it).absolutePath})})}
        }
    }}

    private fun allowedRecording(path:String):File {
        val file=File(path).canonicalFile
        val roots=listOf("utterance_recordings","practice_recordings","call_reports/imports").map{File(appFiles,it).canonicalFile}
        require(file.extension.equals("wav",true) && roots.any{file.toPath().startsWith(it.toPath())}){"通话原声引用不在应用录音目录内"}
        return file
    }
    private suspend fun copy(input:InputStream,out:OutputStream){input.use{val buffer=ByteArray(8192);while(true){
        currentCoroutineContext().ensureActive();val n=it.read(buffer);if(n<0)break;out.write(buffer,0,n)}}}
    private suspend fun readBounded(input:InputStream,limit:Int):ByteArray=input.use { val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
        while(true){currentCoroutineContext().ensureActive();val n=it.read(buffer);if(n<0)break
            require(out.size().toLong()+n<=limit){"单段通话原声超过 20 MB"};out.write(buffer,0,n)};out.toByteArray() }
    private fun checkAudio(bytes:ByteArray){val wav=WavCodec.decodePcm16(bytes)
        require(wav.format.sampleRateHz in listOf(16000,24000) && wav.format.channelCount==1 && wav.format.bitDepth==16){"不支持的通话原声格式"}}
    private fun digest(payload:CallBackupPayload)=Hashing.sha256Hex(EloiseJson.instance.encodeToString(payload))
    private fun validate(payload:CallBackupPayload) {
        require(payload.reports.size in 1..MAX_RECORDS && payload.reports.map{it.id}.distinct().size==payload.reports.size){"通话记录数量或标识无效"}
        require(payload.recordings.size<=MAX_AUDIO_FILES && payload.recordings.map{it.path}.distinct().size==payload.recordings.size){"通话原声清单无效"}
        payload.recordings.forEach{require(AUDIO_PATH.matches(it.path) && it.path=="audio/${it.sha256}.wav" && it.bytes in 45..MAX_AUDIO_BYTES.toLong()){"通话原声清单无效"}}
        require(payload.recordings.sumOf{it.bytes}<=MAX_TOTAL_BYTES){"通话原声总计超过 200 MB"}
        val references=mutableSetOf<String>()
        payload.reports.forEach{report->report.validate()
            require(report.durationMs<=7L*24*3600*1000 && report.lines.size<=2000){"通话记录过长"}
            report.lines.forEach{line->require(line.id.length<=200 && line.text.length<=16000 && (line.scoreReference?.length ?: 0)<=16000 && (line.scoreUnavailable?.length ?: 0)<=1000){"通话内容过长"}
                line.audioPath?.let{require(line.role==ChatRole.USER && AUDIO_PATH.matches(it)){"通话原声引用无效"};references+=it}
                require(!line.audioUnavailable || (line.role==ChatRole.USER && line.audioPath==null)){"缺失原声标记无效"}
                line.pronunciation?.let{score->
                    require(score.overallAccuracy in 0..100 && (score.fluencyScore==null || score.fluencyScore in 0..100) && (score.prosodyScore==null || score.prosodyScore in 0..100)){"发音评分无效"}
                    require(score.wordScores.size<=2000 && score.phoneScores.size<=10000 && score.diagnoses.size<=2000 && score.modelName.length<=500){"发音评分过大"}
                    require(score.wordScores.all{it.accuracyScore in 0..100 && it.startMs>=0 && it.endMs>=it.startMs && it.word.length<=200}){"逐词评分无效"}
                    require(score.phoneScores.all{it.accuracyScore in 0..100 && it.startMs>=0 && it.endMs>=it.startMs && it.word.length<=200 && it.phone.length<=200}){"音素评分无效"}
                }
            }
            report.recap?.let{recap->require(recap.summaryZh.length<=2000 && recap.practiceEn.length<=1000 && recap.practiceZh.length<=4000 && recap.translations.size<=40){"通话复盘无效"}
                require(recap.translations.map{it.id}.distinct().size==recap.translations.size && recap.translations.all{t->t.chinese.length<=4000 && report.lines.any{it.id==t.id}}){"通话翻译引用无效"}}
        }
        require(references==payload.recordings.map{it.path}.toSet()){"通话原声引用不完整"}
    }
    companion object {
        const val MAX_RECORDS=500
        const val MAX_AUDIO_FILES=1000
        const val MAX_MANIFEST_BYTES=8*1024*1024
        const val MAX_AUDIO_BYTES=20*1024*1024
        const val MAX_TOTAL_BYTES=200L*1024*1024
        private val AUDIO_PATH=Regex("audio/[a-f0-9]{64}[.]wav")
    }
}
