package com.eloise.app.core.learning

import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable enum class DailyPurpose(val label:String,val theme:String) {
    EVERYDAY("日常交流","weekend"), TRAVEL("出行点单","cafe"), WORK("工作沟通","work"), INTERVIEW("求职面试","interview"), HOTEL("旅行住宿","hotel"), FAMILY("家庭与朋友","family")
}
@Serializable data class DailyPreferences(val purpose:DailyPurpose=DailyPurpose.EVERYDAY,val minutes:Int=10) {
    fun validate()=apply{require(minutes in listOf(5,10,15,20))}
}
@Serializable data class DailyWordTarget(val word:String,val dueAt:Long)
@Serializable data class DailyBookSnapshot(val id:String,val name:String) {
    fun validate()=apply{require(id.isNotBlank() && id.length<=100 && name.isNotBlank() && name.length<=60)}
}
enum class DailyWordStatus { READY, REVIEWED, SKIPPED, UNAVAILABLE }
@Serializable data class DailyPracticePlan(
    val id:String,val date:String,val createdAt:Long,val preferences:DailyPreferences,val level:Int,
    val words:List<DailyWordTarget>,val baselineReviewIds:Set<String> = emptySet(),
    val skippedWords:Set<String> = emptySet(),val courseSkipped:Boolean=false,val courseRunId:String?=null,
    val wordbook:DailyBookSnapshot?=null,val course:LessonPlan?=null
) {
    val lessonMinutes get()=preferences.minutes-words.size
    fun validate()=apply {
        UUID.fromString(id);LocalDate.parse(date);preferences.validate()
        require(createdAt>=0 && level in 1..6 && words.size<=minOf(5,preferences.minutes/3))
        require(words.map{it.word}.distinct().size==words.size && words.all{EnglishLemmatizer.WORD.matches(it.word) && it.dueAt<=createdAt})
        require(skippedWords.all{word->words.any{it.word==word}} && baselineReviewIds.size<=1000 && baselineReviewIds.all{it.length in 1..200})
        courseRunId?.let{UUID.fromString(it)}
        wordbook?.validate();course?.let{it.validated();require(it.level==level)}
    }
    fun lessonPlan():LessonPlan=(course ?: LessonCatalog.plans(level).single{it.id=="${preferences.purpose.theme}_$level"}).let{base->
        base.copy(id="daily_$id",languageFocus=base.languageFocus+
            " The learner has a rough $lessonMinutes-minute budget including warm-up. Suggest a short exchange, allow early finishing, and do not claim a timer or task is complete.")
    }
    fun wordStatus(target:DailyWordTarget,current:VocabularyWordEntity?,reviews:List<WordReviewEntity>,now:Long):DailyWordStatus=when {
        // A committed review counts, including one performed in the ordinary review tab.
        reviews.any{it.wordLower==target.word && it.reviewedAtEpochMs>=createdAt && it.reviewId !in baselineReviewIds}->DailyWordStatus.REVIEWED
        target.word in skippedWords->DailyWordStatus.SKIPPED
        current!=null && current.nextReviewEpochMs==target.dueAt && target.dueAt<=now->DailyWordStatus.READY
        else->DailyWordStatus.UNAVAILABLE
    }
    fun savedCourse(reports:List<LessonReportEntity>):LessonReport? = reports.firstOrNull{it.reportId==courseRunId}
        ?.let{runCatching{it.report()}.getOrNull()}?.takeIf{it.plan==lessonPlan() && it.startedAt>=createdAt}
}

/** Prefer themes suited to the purpose, then avoid recently practised material. No model calls. */
object DailyCourseSelection {
    fun candidates(level:Int,purpose:DailyPurpose):List<LessonPlan> {
        val themes=when(purpose){
            DailyPurpose.EVERYDAY->emptyList()
            DailyPurpose.TRAVEL->listOf("cafe","hotel","directions","transport","restaurant","shopping","culture","weather")
            DailyPurpose.WORK->listOf("work","presentation","conflict","digital","budget","study","news")
            DailyPurpose.INTERVIEW->listOf("interview","intro","presentation","work","study")
            DailyPurpose.HOTEL->listOf("hotel","directions","restaurant","neighbour","budget")
            DailyPurpose.FAMILY->listOf("family","weekend","event","wellbeing","conflict","culture")
        }
        return LessonCatalog.plans(level).filter{themes.isEmpty() || it.id.substringBeforeLast('_') in themes}
    }
    fun pick(level:Int,purpose:DailyPurpose,reports:List<LessonReportEntity>,date:LocalDate):LessonPlan {
        val candidates=candidates(level,purpose)
        val recent=reports.mapNotNull{runCatching{it.report()}.getOrNull()}.filter{it.turns.isNotEmpty()}
        val last=recent.groupBy{it.plan.title to it.plan.level}.mapValues{(_,runs)->runs.maxOf{it.finishedAt}}
        val oldest=candidates.minOf{last[it.title to it.level] ?: Long.MIN_VALUE}
        val pool=candidates.filter{(last[it.title to it.level] ?: Long.MIN_VALUE)==oldest}
        return pool[Math.floorMod(date.toEpochDay(),pool.size.toLong()).toInt()]
    }
}

object DailyPracticePlanner {
    fun create(preferences:DailyPreferences,level:Int,words:List<VocabularyWordEntity>,reviews:List<WordReviewEntity>,
        now:Long,date:LocalDate,wordbook:DailyBookSnapshot?=null,course:LessonPlan?=null):DailyPracticePlan {
        preferences.validate();require(level in 1..6)
        val targets=words.filter{it.nextReviewEpochMs<=now}.distinctBy{it.wordLower}
            .sortedWith(compareBy<VocabularyWordEntity>{it.nextReviewEpochMs}.thenBy{it.updatedAtEpochMs}.thenBy{it.wordLower})
            .take(minOf(5,preferences.minutes/3)).map{DailyWordTarget(it.wordLower,it.nextReviewEpochMs)}
        return DailyPracticePlan(UUID.randomUUID().toString(),date.toString(),now,preferences,level,targets,
            reviews.filter{it.reviewedAtEpochMs>=now && targets.any{t->t.word==it.wordLower}}.map{it.reviewId}.toSet(),
            wordbook=wordbook,course=course).validate()
    }
}

@Serializable data class DailyPracticeCheckpoint(val version:Int=1,val preferences:DailyPreferences=DailyPreferences(),val plan:DailyPracticePlan?=null) {
    fun validate()=apply{require(version==1);preferences.validate();plan?.validate()}
    fun forDate(date:LocalDate)=plan?.takeIf{it.date==date.toString()}
}
data class DailyPracticeLoaded(val loaded:Boolean=false,val checkpoint:DailyPracticeCheckpoint=DailyPracticeCheckpoint())

/** One private plan. Generation/skipping never writes reviews, evidence, or course reports. */
class DailyPracticeStore(private val directory:File,private val io:CoroutineDispatcher=Dispatchers.IO) {
    private val mutex=Mutex()
    private val _state=MutableStateFlow(DailyPracticeLoaded())
    val state=_state.asStateFlow()
    private val file get()=File(directory,"current.json")
    suspend fun load()=mutex.withLock {withContext(io){
        if(!_state.value.loaded) {
            val checkpoint=if(!file.exists())DailyPracticeCheckpoint() else {
                require(file.isFile && file.length()<=128*1024){"每日练习文件过大或无效"}
                EloiseJson.instance.decodeFromString<DailyPracticeCheckpoint>(file.readText(Charsets.UTF_8)).validate()
            }
            _state.value=DailyPracticeLoaded(true,checkpoint)
        }
    }}
    suspend fun generate(preferences:DailyPreferences,level:Int,words:List<VocabularyWordEntity>,reviews:List<WordReviewEntity>,now:Long,date:LocalDate,
        wordbook:DailyBookSnapshot?=null,course:LessonPlan?=null) {
        val plan=DailyPracticePlanner.create(preferences,level,words,reviews,now,date,wordbook,course)
        mutex.withLock{withContext(io){save(DailyPracticeCheckpoint(preferences=preferences,plan=plan))}}
    }
    suspend fun skipWord(expectedId:String,word:String,skip:Boolean)=edit(expectedId){plan->
        require(plan.words.any{it.word==word});plan.copy(skippedWords=if(skip)plan.skippedWords+word else plan.skippedWords-word)
    }
    suspend fun skipCourse(expectedId:String,skip:Boolean)=edit(expectedId){it.copy(courseSkipped=skip)}
    suspend fun changeCourse(expectedId:String,course:LessonPlan)=edit(expectedId){plan->
        check(plan.courseRunId==null){"课程已经开始，不能更换材料"}
        require(course.level==plan.level);course.validated()
        plan.copy(course=course,courseSkipped=false)
    }
    suspend fun attachCourse(expectedId:String,lesson:ActiveLesson)=edit(expectedId){plan->
        require(lesson.plan.id==plan.lessonPlan().id && lesson.startedAt>=plan.createdAt)
        plan.copy(courseRunId=lesson.id,courseSkipped=false)
    }
    private suspend fun edit(expectedId:String,change:(DailyPracticePlan)->DailyPracticePlan)=mutex.withLock{withContext(io){
        val previous=_state.value.checkpoint
        val plan=checkNotNull(previous.plan){"请先生成每日练习"}
        check(plan.id==expectedId){"每日练习已更新，请重新打开"}
        save(previous.copy(plan=change(plan).validate()))
    }}
    private fun save(checkpoint:DailyPracticeCheckpoint) {
        val bytes=EloiseJson.instance.encodeToString(checkpoint.validate()).toByteArray(Charsets.UTF_8)
        require(bytes.size<=128*1024)
        check(directory.isDirectory || directory.mkdirs()){"无法保存每日练习"}
        val pending=File.createTempFile(".daily-",".pending",directory)
        try {
            FileOutputStream(pending).use{it.write(bytes);it.fd.sync()}
            Files.move(pending.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
            _state.value=DailyPracticeLoaded(true,checkpoint)
        } finally {pending.delete()}
    }
}
