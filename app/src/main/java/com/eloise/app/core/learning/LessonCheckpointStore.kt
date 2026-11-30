package com.eloise.app.core.learning

import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable

@Serializable private data class LessonCheckpoint(val version:Int=1,val lesson:ActiveLesson)

/** Private atomic checkpoint. A malformed file is retained until explicit discard. */
class LessonCheckpointStore(private val directory:File) {
    private val file get()=File(directory,"current.json")
    fun load():ActiveLesson? {
        if(!file.exists())return null
        require(file.isFile && file.length()<=MAX_BYTES)
        val checkpoint=EloiseJson.instance.decodeFromString<LessonCheckpoint>(file.readText(Charsets.UTF_8))
        require(checkpoint.version==1);return validate(checkpoint.lesson)
    }
    fun save(lesson:ActiveLesson?) {
        if(lesson==null){check(!file.exists() || file.delete()){"无法清理课程进度"};return}
        val bytes=EloiseJson.instance.encodeToString(LessonCheckpoint(lesson=validate(lesson))).toByteArray(Charsets.UTF_8)
        require(bytes.size<=MAX_BYTES);check(directory.isDirectory || directory.mkdirs())
        val pending=File.createTempFile(".lesson-",".pending",directory)
        try {
            FileOutputStream(pending).use{it.write(bytes);it.fd.sync()}
            Files.move(pending.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
        }finally{pending.delete()}
    }
    companion object {
        const val MAX_BYTES=8L*1024*1024
        fun validate(lesson:ActiveLesson)=lesson.apply {
            java.util.UUID.fromString(id);require(sessionId.isNotBlank() && sessionId.length<=128 && startedAt>=0)
            plan.validated();require(turns.size<=15 && turns.map{it.id}.distinct().size==turns.size)
            require(checkedGoals.all{it in plan.goals.indices})
            require(turns.all{it.id.isNotBlank() && it.id.length<=180 && it.text.isNotBlank() && it.text.length<=100_000 && it.reply.length<=100_000 &&
                it.matchedWords.all{word->plan.words.any{target->target.word==word}} && (it.audioRelativePath?.length ?: 0)<=1000})
            report?.let{require(it.id==id && it.plan==plan && it.startedAt==startedAt && it.finishedAt>=startedAt && it.turns==turns && it.checkedGoals==checkedGoals)}
            require(phase !in setOf(LessonPhase.SAVING,LessonPhase.SAVE_FAILED,LessonPhase.FINISHED) || report!=null)
        }
    }
}
