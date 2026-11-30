package com.eloise.app.core.storage

import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.pipeline.LiveSessionUiState
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
data class SavedChatSession(
    val version: Int = 1,
    val sessionId: String,
    val bubbles: List<ConversationBubble>,
    val practiceSettings: SessionPracticeSettings = SessionPracticeSettings(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val companionId:String?=null,
    val contextArchive:com.eloise.app.core.context.ChatContextArchive?=null
) {
    fun validate(): SavedChatSession = apply {
        require(version == 1 && sessionId.isNotBlank() && sessionId.length <= 128)
        require(companionId==null || companionId.isNotBlank() && companionId.length<=200)
        contextArchive?.let{it.validate();require(it.sessionId==sessionId && (companionId==null || it.owner==companionId))}
        require(bubbles.size <= 100_000 && bubbles.map { it.id }.distinct().size == bubbles.size)
        require(bubbles.all { it.id.isNotBlank() && it.id.length <= 200 && it.role != ChatRole.SYSTEM && it.text.length <= 100_000 })
        bubbles.forEach{bubble->bubble.speechTranscript?.let{transcript->
            require(bubble.role==ChatRole.USER && transcript.recognizedText.isNotBlank() && transcript.recognizedText.length<=100_000)
            transcript.correctionOf?.let{source->require(source.isNotBlank() && source.length<=200 && source!=bubble.id)}
        }}
    }

    companion object {
        fun capture(state: LiveSessionUiState): SavedChatSession = if (state.isLessonSession) {
            // Entering a lesson explicitly clears chat, but unfinished lessons never become free chat.
            SavedChatSession(sessionId = state.sessionId, bubbles = emptyList(),companionId=state.companionId)
        } else SavedChatSession(sessionId = state.sessionId, bubbles = state.bubbles, practiceSettings = state.practiceSettings,companionId=state.companionId,contextArchive=state.contextArchive)
    }
}

interface ChatSessionStorage {
    suspend fun load(): SavedChatSession?
    suspend fun save(session: SavedChatSession)
}

internal fun restoreChatSession(saved:SavedChatSession,recordingRoots:List<File>):SavedChatSession = saved.validate().copy(
    bubbles=saved.bubbles.map{bubble->
        val audio=bubble.localUserAudioPath?.let{path->
            val file=File(path).canonicalFile
            file.takeIf{it.isFile && recordingRoots.any{root->it.toPath().startsWith(root.canonicalFile.toPath()) && it!=root.canonicalFile}}?.path
        }
        bubble.copy(localUserAudioPath=audio,audioUnavailable=bubble.audioUnavailable || (bubble.localUserAudioPath!=null && audio==null),
            isStreaming=false,isAssessingPronunciation=false,replyInterrupted=bubble.replyInterrupted || bubble.isStreaming)
    })

/** One private current session; atomic replacement preserves the previous checkpoint on failure. */
class ChatSessionStore(
    private val directory: File,
    private val recordingRoots: List<File>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) : ChatSessionStorage {
    private val file get() = File(directory, "current.json")
    override suspend fun load(): SavedChatSession? = withContext(dispatcher) {
        if (!file.exists()) return@withContext null
        require(file.isFile && file.length() <= MAX_BYTES) { "聊天记录文件过大或无效" }
        restoreChatSession(EloiseJson.instance.decodeFromString<SavedChatSession>(file.readText(Charsets.UTF_8)),recordingRoots)
    }

    override suspend fun save(session: SavedChatSession) = withContext(dispatcher) {
        val bytes = EloiseJson.instance.encodeToString(session.validate()).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "聊天记录超过本地保存上限" }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建聊天记录目录" }
        val pending = File.createTempFile(".current-", ".pending", directory)
        try {
            FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
            currentCoroutineContext().ensureActive()
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            Unit
        } finally { pending.delete() }
    }

    companion object { internal const val MAX_BYTES = 32L * 1024 * 1024 }
}
