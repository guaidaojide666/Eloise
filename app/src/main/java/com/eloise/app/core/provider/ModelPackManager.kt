package com.eloise.app.core.provider

import com.eloise.app.core.serialization.Hashing
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Protocol
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

@Serializable
data class ModelPackArtifact(
    val relativeFileName: String,
    val downloadUrl: String,
    val expectedSha256Hex: String,
    val expectedSizeBytes: Long
)

@Serializable
data class ModelPackSpec(
    val id: String,
    val title: String,
    val summary: String,
    val estimatedSizeMb: Int,
    val version: String,
    val artifacts: List<ModelPackArtifact>
)

object ModelPackCatalog {
    val TARGET_SPEECH = ModelPackSpec(
        id="pack_target_speech_voxlock_int8",title="重叠人声提取包",summary="实验性：根据录入样本，在手机上提取你的声音。",estimatedSizeMb=79,version="1.0.0",
        artifacts=listOf(
            ModelPackArtifact("enroll.onnx","https://github.com/arbazsiddiqui/voxlock/releases/download/sherpa-onnx-models/voxlock_enroll.onnx","5d06048c156bb8cd422d29848e6d38fb26a7b39f6f7fd92eccf2a6ed1ce003c6",12476014L),
            ModelPackArtifact("chunk-int8.onnx","https://github.com/arbazsiddiqui/voxlock/releases/download/sherpa-onnx-models/voxlock_chunk_int8.onnx","df61a9d0062b0adbcf1182302b1eb8b815f15ac47ea4923e8e164c1aff64121d",66608910L),
            ModelPackArtifact("LICENSE.txt","https://raw.githubusercontent.com/arbazsiddiqui/voxlock/ece71a250e31c13b9a02700d51f65c0b8a8eae1e/LICENSE","cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30",11358L),
            ModelPackArtifact("NOTICE.txt","https://raw.githubusercontent.com/arbazsiddiqui/voxlock/ece71a250e31c13b9a02700d51f65c0b8a8eae1e/NOTICE","245ce5d9925659adae2f664a2f4886f11dceabc1c9a99d151a9140afecb0d457",940L)
        ))
    val OWNER_VOICE = ModelPackSpec(
        id="pack_owner_voice_campplus_en",title="我的声音识别包",summary="在手机本地比对已录入的声音，辅助忽略其他人。",estimatedSizeMb=29,version="1.0.0",
        artifacts=listOf(
            ModelPackArtifact("speaker.onnx","https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx","98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5",29596979L),
            ModelPackArtifact("LICENSE.txt","https://raw.githubusercontent.com/modelscope/3D-Speaker/b6ea24f428a178c02b7ef9d6900569050448c8a1/LICENSE","c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4",11357L)
        ))
    val PHONEME_WAV2VEC2_GOPT = ModelPackSpec(
        id = "pack_phoneme_wav2vec2_gopt_int8",
        title = "端侧音素识别（Wav2Vec2）",
        summary = "安装后在语音消息下显示模型识别的 IPA 音素，供发音对照。",
        estimatedSizeMb = 356,
        version = "1.0.0",
        artifacts = ModelPackSources.phoneme
    )

    val SMART_TURN_V3 = ModelPackSpec(
        id = "pack_smart_turn_v3_int8",
        title = "电话判停模型（Pipecat Smart Turn）",
        summary = "实时聊天中辅助判断语句是否结束，给思考停顿更多等待时间。",
        estimatedSizeMb = 9,
        version = "3.2.0",
        artifacts = listOf(
            ModelPackArtifact(
                relativeFileName = "smart-turn-v3.2-cpu.onnx",
                downloadUrl = "https://huggingface.co/pipecat-ai/smart-turn-v3/resolve/f766f81/smart-turn-v3.2-cpu.onnx",
                expectedSha256Hex = "2bb026316b14a660486a75b1733cd3fbab8c2fd0314dc9af7be49f8cca967e4f",
                expectedSizeBytes = 8_679_182L
            )
        )
    )

    val KOKORO_MULTIVOICE_TTS = ModelPackSpec(
        id = "pack_kokoro_multivoice_int8",
        title = "多角色英美音离线语音包 (Kokoro-82M INT8)",
        summary = "安装后使用本地英语语音合成，可选择美音或英音。",
        estimatedSizeMb = 155,
        version = "1.0.0",
        artifacts = ModelPackSources.kokoro
    )

    val ZIPFORMER_STREAMING_ASR = ModelPackSpec(
        id = "pack_zipformer_streaming_en_int8",
        title = "电话模式本地流式识别包 (Streaming Zipformer)",
        summary = "安装后使用本地 Zipformer 模型识别英语录音。",
        estimatedSizeMb = 73,
        version = "1.0.0",
        artifacts = ModelPackSources.zipformer
    )

    val allBuiltInSpecs: List<ModelPackSpec> = listOf(
        PHONEME_WAV2VEC2_GOPT,
        SMART_TURN_V3,
        KOKORO_MULTIVOICE_TTS,
        ZIPFORMER_STREAMING_ASR,
        OWNER_VOICE,
        TARGET_SPEECH
    )
}

sealed interface ModelPackState {
    data object Unavailable : ModelPackState
    data object NotInstalled : ModelPackState
    data class Downloading(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val attempt:Int=1
    ) : ModelPackState {
        val progressFraction: Float
            get() = if (totalBytes > 0L) {
                (bytesDownloaded.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    data object Verifying : ModelPackState
    data class Ready(val installDir: File, val version: String) : ModelPackState
    data class Failed(val errorMessage: String, val resumableBytes: Long) : ModelPackState
}

/**
 * Manages downloadable open-source ONNX model packs with HTTP Range resume,
 * SHA-256 verification and atomic promotion, keeping model weights outside the APK.
 */
class ModelPackManager(
    private val packsRootDir: File,
    private val httpClient: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val packLocks = Mutex()
    private val mutexByPackId = mutableMapOf<String, Mutex>()
    private val downloads=ConcurrentHashMap<String,Job>()
    private val downloadClient=httpClient.newBuilder().retryOnConnectionFailure(false).build()
    private val recoveryClient=downloadClient.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()

    fun pauseDownload(packId:String){downloads[packId]?.cancel()}

    private val _states = MutableStateFlow<Map<String, ModelPackState>>(emptyMap())
    val states: StateFlow<Map<String, ModelPackState>> = _states.asStateFlow()

    suspend fun refreshInstalledStates(specs: List<ModelPackSpec> = ModelPackCatalog.allBuiltInSpecs) =
        withContext(ioDispatcher) {
            for (spec in specs) {
                getPackMutex(spec.id).withLock {
                    if (_states.value[spec.id] == null) {
                        val state = inspectPackOnDisk(spec)
                        _states.update { it + (spec.id to state) }
                    }
                }
            }
        }

    fun isPackReady(packId: String): Boolean = _states.value[packId] is ModelPackState.Ready

    fun installedDirectory(spec: ModelPackSpec): File? =
        (inspectPackOnDisk(spec) as? ModelPackState.Ready)?.installDir

    suspend fun downloadAndInstall(spec: ModelPackSpec): Result<File> = withContext(ioDispatcher) {
        validateSpec(spec)
        val job=currentCoroutineContext().job
        if(downloads.putIfAbsent(spec.id,job)!=null)return@withContext Result.failure(IllegalStateException("该模型包正在下载"))
        try {
        val mutex = getPackMutex(spec.id)
        mutex.withLock {
            if (spec.artifacts.isEmpty()) {
                _states.update { it + (spec.id to ModelPackState.Unavailable) }
                return@withLock Result.failure(IllegalStateException("该模型包暂未开放下载"))
            }
            val installed = inspectPackOnDisk(spec)
            if (installed is ModelPackState.Ready) {
                _states.update { it + (spec.id to installed) }
                return@withLock Result.success(installed.installDir)
            }
            runCatching {
                val stagingDir = File(packsRootDir, ".staging/${spec.id}_${spec.version}")
                if (!stagingDir.exists() && !stagingDir.mkdirs()) {
                    throw IOException("无法创建模型缓存目录: ${stagingDir.absolutePath}")
                }

                val totalExpected = spec.artifacts.sumOf { it.expectedSizeBytes.coerceAtLeast(0L) }
                _states.update { it + (spec.id to ModelPackState.Downloading(countStagingBytes(spec), totalExpected)) }
                var cumulativeCompleted = 0L

                for (artifact in spec.artifacts) {
                    currentCoroutineContext().ensureActive()
                    val partFile = File(stagingDir, "${artifact.relativeFileName}.part")
                    partFile.parentFile?.mkdirs()

                    downloadSingleArtifactWithResume(
                        packId = spec.id,
                        artifact = artifact,
                        partFile = partFile,
                        alreadyCompletedBeforeThisFile = cumulativeCompleted,
                        overallTotalBytes = totalExpected
                    )

                    if (partFile.length() != artifact.expectedSizeBytes) {
                        if (partFile.length() > artifact.expectedSizeBytes) partFile.delete()
                        throw DownloadFailure("模型文件未完整下载，请继续下载")
                    }

                    _states.update { it + (spec.id to ModelPackState.Verifying) }
                    val actualHash = sha256FileHex(partFile)
                    if (!actualHash.equals(artifact.expectedSha256Hex, ignoreCase = true)) {
                        partFile.delete()
                        throw DownloadFailure("模型文件校验失败，请重新下载")
                    }

                    val verifiedStagingFile = File(stagingDir, artifact.relativeFileName)
                    currentCoroutineContext().ensureActive()
                    if (verifiedStagingFile.exists()) verifiedStagingFile.delete()
                    if (!partFile.renameTo(verifiedStagingFile)) {
                        partFile.copyTo(verifiedStagingFile, overwrite = true)
                        partFile.delete()
                    }
                    cumulativeCompleted += verifiedStagingFile.length()
                }

                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                val finalDir = finalPackDir(spec)
                finalDir.parentFile?.mkdirs()
                if (finalDir.exists()) {
                    finalDir.deleteRecursively()
                }
                if (!stagingDir.renameTo(finalDir)) {
                    stagingDir.copyRecursively(finalDir, overwrite = true)
                    stagingDir.deleteRecursively()
                }
                File(finalDir, READY_MARKER_FILE).writeText(readyFingerprint(spec))

                _states.update { it + (spec.id to ModelPackState.Ready(finalDir, spec.version)) }
                finalDir
                }
            }.onFailure { err ->
                val partialBytes = countStagingBytes(spec)
                if (err is CancellationException) {
                    _states.update { it + (spec.id to ModelPackState.Failed("下载已暂停，可继续下载", partialBytes)) }
                    throw err
                }
                _states.update {
                    it + (spec.id to ModelPackState.Failed(if(err is DownloadFailure)err.message ?: "下载失败" else "下载未完成，请检查网络或存储空间后重试", partialBytes))
                }
            }
        }
        }finally{downloads.remove(spec.id,job)}
    }

    suspend fun deletePack(spec: ModelPackSpec) = withContext(ioDispatcher) {
        validateSpec(spec)
        val mutex = getPackMutex(spec.id)
        mutex.withLock {
            finalPackDir(spec).deleteRecursively()
            File(packsRootDir, ".staging/${spec.id}_${spec.version}").deleteRecursively()
            _states.update { it + (spec.id to ModelPackState.NotInstalled) }
        }
    }

    private suspend fun downloadSingleArtifactWithResume(
        packId: String,
        artifact: ModelPackArtifact,
        partFile: File,
        alreadyCompletedBeforeThisFile: Long,
        overallTotalBytes: Long
    ) {
        val verifiedSibling=File(partFile.parentFile,partFile.name.removeSuffix(".part"))
        if(verifiedSibling.isFile && verifiedSibling.length()==artifact.expectedSizeBytes && sha256FileHex(verifiedSibling).equals(artifact.expectedSha256Hex,true)) {
            partFile.delete()
            if(verifiedSibling.renameTo(partFile))return
        }
        for(attempt in 1..3) {
            currentCoroutineContext().ensureActive()
            if(partFile.length()>artifact.expectedSizeBytes)partFile.delete()
            if(partFile.isFile && partFile.length()==artifact.expectedSizeBytes)return
            _states.update{it+(packId to ModelPackState.Downloading(alreadyCompletedBeforeThisFile+partFile.length(),overallTotalBytes,attempt))}
            try {
                downloadAttempt(if(attempt==1)downloadClient else recoveryClient,artifact,partFile){bytes->
                    _states.update{it+(packId to ModelPackState.Downloading(alreadyCompletedBeforeThisFile+bytes,overallTotalBytes,attempt))}
                }
                if(partFile.length()!=artifact.expectedSizeBytes)throw DownloadFailure("连接中断，文件尚未完整下载",retryable=true)
                return
            } catch(cancelled:CancellationException){throw cancelled}
            catch(failure:DownloadFailure) {
                if(failure.discardPartial)partFile.delete()
                if(!failure.retryable || attempt==3)throw failure
                delay(500L*attempt)
            }
        }
    }

    /** Keep the continuation suspended through body consumption, so cancel closes the actual call.
     * Join the callback's cleanup before releasing the pack lock or counting resumable bytes. */
    private suspend fun downloadAttempt(client:OkHttpClient,artifact:ModelPackArtifact,part:File,progress:(Long)->Unit) {
        val context=currentCoroutineContext()
        val offset=part.length()
        val request=Request.Builder().url(artifact.downloadUrl).header("Accept-Encoding","identity").apply{
            if(offset>0)header("Range","bytes=$offset-")
        }.build()
        val call=client.newCall(request)
        val finished=CompletableDeferred<Unit>()
        try {
            suspendCancellableCoroutine<Result<Unit>>{continuation->
                continuation.invokeOnCancellation{call.cancel()}
                val callback=object:Callback {
                    override fun onFailure(call:Call,e:IOException) {
                        try{continuation.resume(Result.failure(networkFailure(e)))}finally{finished.complete(Unit)}
                    }
                    override fun onResponse(call:Call,response:Response) {
                        val result=runCatching{response.use {
                            context.ensureActive()
                            if(it.code==416 && offset>0)throw DownloadFailure("续传位置失效，重新下载",true,true)
                            if(it.code !in listOf(200,206))throw DownloadFailure("下载 HTTP ${it.code}",it.code in listOf(408,500,502,503,504))
                            if(it.header("Content-Encoding")?.let{encoding->!encoding.equals("identity",true)}==true)
                                throw DownloadFailure("下载响应编码不支持续传")
                            val body=it.body ?: throw DownloadFailure("下载响应为空")
                            val append=it.code==206 && offset>0
                            val start=if(append)offset else 0L
                            val expectedBody=if(it.code==206) {
                                val range=Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(it.header("Content-Range").orEmpty())
                                val numbers=range?.groupValues?.drop(1)?.map{n->n.toLongOrNull()}
                                if(numbers==null || numbers.any{n->n==null} || numbers[0]!=offset || numbers[2]!=artifact.expectedSizeBytes || numbers[1]!!<offset || numbers[1]!!>=artifact.expectedSizeBytes)
                                    throw DownloadFailure("续传响应范围无效",offset>0,offset>0)
                                numbers[1]!!-offset+1
                            } else artifact.expectedSizeBytes
                            if(body.contentLength()>=0 && body.contentLength()!=expectedBody)throw DownloadFailure("下载响应大小与模型版本不符")
                            FileOutputStream(part,append).use{out->
                                var written=0L
                                body.byteStream().use{input->
                                    val buffer=ByteArray(32*1024)
                                    while(true) {
                                        context.ensureActive()
                                        val read=try{input.read(buffer)}catch(e:IOException){throw networkFailure(e)}
                                        if(read<0)break
                                        context.ensureActive()
                                        if(written+read>expectedBody || start+written+read>artifact.expectedSizeBytes)
                                            throw DownloadFailure("下载内容超过模型版本大小",discardPartial=true)
                                        out.write(buffer,0,read);written+=read;progress(start+written)
                                    }
                                }
                                out.fd.sync()
                                if(written!=expectedBody)throw DownloadFailure("连接中断，文件尚未完整下载",true)
                            }
                        }}
                        try{continuation.resume(result)}finally{finished.complete(Unit)}
                    }
                }
                try{call.enqueue(callback)}catch(e:Exception){continuation.resume(Result.failure(e));finished.complete(Unit)}
            }.getOrThrow()
        }finally{withContext(NonCancellable){finished.await()}}
    }
    private class DownloadFailure(message:String,val retryable:Boolean=false,val discardPartial:Boolean=false):IOException(message)
    private fun networkFailure(error:IOException)=DownloadFailure(
        if(error is SSLHandshakeException || error is SSLPeerUnverifiedException)"下载连接的安全校验失败，请检查网络" else "下载连接中断，可继续下载",
        error !is SSLHandshakeException && error !is SSLPeerUnverifiedException)

    private fun validateSpec(spec:ModelPackSpec) {
        require(Regex("[A-Za-z0-9_-]{1,100}").matches(spec.id) && Regex("[A-Za-z0-9_.-]{1,100}").matches(spec.version) && spec.version !in listOf(".",".."))
        require(spec.artifacts.map{it.relativeFileName}.distinct().size==spec.artifacts.size)
        spec.artifacts.forEach{artifact->
            require(artifact.expectedSizeBytes>0 && Regex("[a-fA-F0-9]{64}").matches(artifact.expectedSha256Hex))
            require(artifact.relativeFileName.split('/').all{it.isNotBlank() && it !in listOf(".","..") && !it.contains('\\') && !it.contains(':')})
        }
    }

    private fun inspectPackOnDisk(spec: ModelPackSpec): ModelPackState {
        if (spec.artifacts.isEmpty()) return ModelPackState.Unavailable
        val dir = finalPackDir(spec)
        val marker = File(dir, READY_MARKER_FILE)
        if (marker.isFile && runCatching { marker.readText() == readyFingerprint(spec) }.getOrDefault(false)) {
            val allFilesExist = spec.artifacts.all {
                val artifact = File(dir, it.relativeFileName)
                artifact.isFile && artifact.length() == it.expectedSizeBytes
            }
            if (allFilesExist) {
                return ModelPackState.Ready(dir, spec.version)
            }
        }
        val partial = countStagingBytes(spec)
        return if (partial > 0L) {
            ModelPackState.Failed("上次下载未完成，可继续断点续传", partial)
        } else {
            ModelPackState.NotInstalled
        }
    }

    private fun countStagingBytes(spec: ModelPackSpec): Long {
        val stagingDir = File(packsRootDir, ".staging/${spec.id}_${spec.version}")
        if (!stagingDir.isDirectory) return 0L
        return spec.artifacts.sumOf{artifact->
            maxOf(File(stagingDir,artifact.relativeFileName).length(),File(stagingDir,artifact.relativeFileName+".part").length()).coerceAtMost(artifact.expectedSizeBytes)
        }
    }

    private fun finalPackDir(spec: ModelPackSpec): File =
        File(packsRootDir, "installed/${spec.id}/${spec.version}")

    private fun readyFingerprint(spec: ModelPackSpec): String =
        Hashing.sha256Hex("${spec.id}:${spec.version}:${spec.artifacts.joinToString { it.expectedSha256Hex }}")

    private suspend fun getPackMutex(packId: String): Mutex = packLocks.withLock {
        mutexByPackId.getOrPut(packId) { Mutex() }
    }

    private suspend fun sha256FileHex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val READY_MARKER_FILE = ".pack_ready_sha256"
    }
}
