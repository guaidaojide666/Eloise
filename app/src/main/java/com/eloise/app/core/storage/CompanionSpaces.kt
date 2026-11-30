package com.eloise.app.core.storage

import com.eloise.app.core.serialization.Hashing
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Existing shared data belongs to the selected role at the first successful upgrade. */
class CompanionSpaces(private val files:File) {
    private val initialized=CompletableDeferred<Unit>()
    private val _role=MutableStateFlow("eloise")
    val role=_role.asStateFlow()
    lateinit var legacyOwner:String;private set
    suspend fun initialize(selected:String)=withContext(Dispatchers.IO) {
        val root=File(files,"companion_spaces");check(root.isDirectory || root.mkdirs())
        val marker=File(root,"legacy-owner.txt")
        if(marker.exists())legacyOwner=marker.readText(Charsets.UTF_8).also{require(it.isNotBlank() && it.length<=200)}
        else {
            require(selected.isNotBlank() && selected.length<=200)
            val pending=File.createTempFile("owner-",".pending",root)
            try {java.io.FileOutputStream(pending).use{it.write(selected.toByteArray(Charsets.UTF_8));it.fd.sync()}
                Files.move(pending.toPath(),marker.toPath(),StandardCopyOption.ATOMIC_MOVE)}finally{pending.delete()}
            legacyOwner=selected
        }
        _role.value=selected;initialized.complete(Unit)
    }
    suspend fun awaitReady(){initialized.await()}
    fun select(id:String){require(id.isNotBlank() && id.length<=200);_role.value=id}
    fun directory(role:String,kind:String):File {
        check(::legacyOwner.isInitialized);require(kind in setOf("chat_session","chat_history","call_reports"))
        return if(role==legacyOwner)File(files,kind) else File(files,"companion_spaces/${Hashing.sha256Hex(role)}/$kind")
    }
}

class CompanionChatStorage(private val spaces:CompanionSpaces,private val roots:List<File>):ChatSessionStorage {
    private fun store(id:String)=ChatSessionStore(spaces.directory(id,"chat_session"),roots)
    override suspend fun load():SavedChatSession? {spaces.awaitReady();return loadFor(spaces.role.value)}
    suspend fun loadFor(id:String):SavedChatSession {spaces.awaitReady()
        val saved=store(id).load()
        require(saved?.companionId==null || saved.companionId==id){"聊天文件属于其他角色"}
        return saved?.copy(companionId=id) ?: SavedChatSession(sessionId=java.util.UUID.randomUUID().toString(),bubbles=emptyList(),companionId=id)
    }
    override suspend fun save(session:SavedChatSession){spaces.awaitReady()
        val owner=requireNotNull(session.companionId){"聊天缺少所属角色"}
        // Keep old disk payloads and historical checksums unchanged; identity is attached at the boundary.
        store(owner).save(session.copy(companionId=null))
    }
}
