package com.eloise.app.core.learning

import android.content.Context
import androidx.room.withTransaction
import com.eloise.app.core.model.WordEvidenceLevel
import com.eloise.app.core.storage.*
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

class LearningRepository(private val db: EloiseDatabase, context: Context,
                         private val now: () -> Long = System::currentTimeMillis) {
    private val assets = context.applicationContext.assets
    private val dao = db.learningAssetDao()
    val words = dao.observeWords()
    val sentences = dao.observeSentences()
    val evidence = dao.observeEvidence()
    private val morphology by lazy {
        val dictionaries = listOf("noun","verb","adj","adv").associateWith { pos ->
            assets.open("wordnet/$pos.txt").bufferedReader().use { it.readLines().toSet() }
        }
        val exceptions = dictionaries.keys.associateWith { pos ->
            assets.open("wordnet/$pos.exc").bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() }.associate { line ->
                    val parts = line.trim().split(Regex("\\s+")); parts.first() to parts.drop(1)
                }
            }
        }
        EnglishLemmatizer(dictionaries, exceptions)
    }
    suspend fun lemmas(word: String) = withContext(Dispatchers.IO) { morphology.candidates(word) }
    suspend fun lessonMatcher(targets:Set<String>):(String)->Set<String> = withContext(Dispatchers.IO) {
        val analyzer=morphology
        val token=Regex("[A-Za-z]+(?:['’-][A-Za-z]+)*")
        val match:(String)->Set<String> = {text->token.findAll(text).mapNotNull{word->analyzer.candidates(word.value).filter{it in targets}.singleOrNull()}.toSet()}
        match
    }

    suspend fun saveWord(lemma: String, meaning: String, context: String, sessionId: String) = withContext(Dispatchers.IO) {
        require(EnglishLemmatizer.WORD.matches(lemma)) { "请输入一个英文单词" }
        require(meaning.length <= 1000 && context.length <= 5000)
        db.withTransaction {
            val previous = dao.getWord(lemma)
            val timestamp = now()
            dao.upsertWords(listOf(previous?.copy(chineseMeaning = meaning.trim(), updatedAtEpochMs = timestamp)
                ?: VocabularyWordEntity(lemma, lemma, "", meaning.trim(), updatedAtEpochMs = timestamp)))
            if (previous == null) dao.upsertEvidenceLogs(listOf(WordEvidenceLogEntity(UUID.randomUUID().toString(),
                lemma, sessionId, WordEvidenceLevel.SEEN_HEARD, context, timestamp)))
        }
    }

    suspend fun saveSentence(text: String, translation: String = "") = withContext(Dispatchers.IO) {
        val clean = text.trim()
        require(clean.isNotBlank() && clean.length <= 5000)
        val id = com.eloise.app.core.serialization.Hashing.sha256Hex(clean)
        db.withTransaction {
            if (dao.getAllFavoriteSentences().none { it.sentenceId == id }) {
                dao.upsertFavoriteSentences(listOf(FavoriteSentenceEntity(id, clean, translation.trim(), "FREE_TALK", now())))
            }
        }
    }

    /** Explicit self-rated reviews update the schedule, never manufacture spoken mastery evidence. */
    suspend fun review(word: String, expectedDue: Long, rating: Int): Fsrs5.Schedule = withContext(Dispatchers.IO) {
        db.withTransaction {
            val current = requireNotNull(dao.getWord(word)) { "单词已被移除" }
            val timestamp = now()
            check(current.nextReviewEpochMs == expectedDue && current.nextReviewEpochMs <= timestamp) { "此卡已更新，请刷新后复习" }
            val plan = Fsrs5.schedule(current.fsrsStability, current.fsrsDifficulty,
                db.reviewDao().lastReview(word), timestamp, rating)
            dao.upsertWords(listOf(current.copy(fsrsStability=plan.stability, fsrsDifficulty=plan.difficulty,
                nextReviewEpochMs=plan.dueAt, updatedAtEpochMs=timestamp)))
            db.reviewDao().insertAll(listOf(WordReviewEntity(UUID.randomUUID().toString(), word, rating,
                timestamp, plan.stability, plan.difficulty, plan.dueAt)))
            plan
        }
    }
    suspend fun deleteWord(word: String) = db.withTransaction {
        db.reviewDao().deleteWord(word); dao.deleteEvidence(word); dao.deleteWord(word)
    }
    suspend fun deleteSentence(id: String) = db.withTransaction {db.sentencePracticeDao().deleteSentence(id);dao.deleteSentence(id)}
    suspend fun saveSentencePractice(record:SentencePracticeEntity,stillCurrent:()->Boolean)=withContext(Dispatchers.IO) {
        record.validate()
        db.withTransaction {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            check(stillCurrent()){"本次练习已取消"}
            check(dao.getSentence(record.sentenceId)?.englishText==record.referenceText){"收藏句已被移除或变化，本次未保存"}
            db.sentencePracticeDao().insert(listOf(record))
            check(stillCurrent()){"本次练习已取消"}
        }
    }
    suspend fun currentWords()=withContext(Dispatchers.IO){dao.getAllWords()}

    /** Card and first FSRS review commit together; retries cannot create a second schedule or evidence. */
    suspend fun learnNewWord(plan:WordbookDailyPlan,target:BookWord,rating:Int)=withContext(Dispatchers.IO){
        plan.validated();require(target in plan.words);require(rating in 1..4)
        db.withTransaction {
            val id=plan.reviewId(target.word)
            if(db.reviewDao().get(id)!=null)return@withTransaction
            check(dao.getWord(target.word)==null){"这个词已在其他地方加入学习，已保留原来的复习进度"}
            val timestamp=now()
            val schedule=Fsrs5.schedule(0.0,5.0,null,timestamp,rating)
            dao.upsertWords(listOf(target.target().copy(fsrsStability=schedule.stability,fsrsDifficulty=schedule.difficulty,
                nextReviewEpochMs=schedule.dueAt,updatedAtEpochMs=timestamp)))
            db.reviewDao().insertAll(listOf(WordReviewEntity(id,target.word,rating,timestamp,
                schedule.stability,schedule.difficulty,schedule.dueAt)))
        }
    }
    suspend fun dueWords()=dao.getDueWords(now())

    /** Selecting a book is not evidence that its words were seen or spoken. */
    suspend fun addVocabularyTargets(targets:List<BookWord>)=withContext(Dispatchers.IO){db.withTransaction{
        require(targets.size<=100)
        val missing=targets.distinctBy{it.word}.filter{dao.getWord(it.validated().word)==null}
        dao.upsertWords(missing.map{VocabularyWordEntity(it.word,it.word,"",it.meaning,updatedAtEpochMs=now())})
    }}

    /** ASR text is usage evidence, not a separate pronunciation or vocabulary exam. */
    suspend fun recordUtterance(id: String, sessionId: String, text: String, spoken: Boolean, assisted: Boolean = false, guided:Boolean=false,
        guidedCues:Map<String,String> = emptyMap()) = withContext(Dispatchers.IO) {
        val tokens = Regex("[A-Za-z]+(?:['’-][A-Za-z]+)*").findAll(text).map { it.value }.toList()
        val candidates = tokens.map { morphology.candidates(it) }
        val cuedWords=guidedCues.filter{(word,reply)->Regex("[A-Za-z]+(?:['’-][A-Za-z]+)*").findAll(reply)
            .any{word in morphology.candidates(it.value)}}.keys
        db.withTransaction {
            val tracked = dao.getAllWords().associateBy { it.wordLower }
            val matched = candidates.mapNotNull { choices -> choices.filter { it in tracked }.singleOrNull() }.toSet()
            val logs = dao.getAllEvidenceLogs()
            val timestamp = now()
            matched.forEach { word ->
                val logId = "${id}_$word"
                if (logs.any { it.logId == logId }) return@forEach
                val prior = logs.filter { it.wordLower == word && it.evidenceLevel.rank >= 4 }
                val level = when {
                    !spoken -> WordEvidenceLevel.SEEN_HEARD
                    assisted -> WordEvidenceLevel.PROMPTED_READ
                    guided || word in cuedWords -> WordEvidenceLevel.GUIDED_USED
                    prior.any { timestamp - it.recordedAtEpochMs >= Fsrs5.DAY_MS } -> WordEvidenceLevel.DELAYED_RECALLED
                    else -> WordEvidenceLevel.INDEPENDENT_USED
                }
                val current = tracked.getValue(word)
                dao.upsertWords(listOf(current.copy(highestEvidence = if(level.rank > current.highestEvidence.rank) level else current.highestEvidence)))
                dao.upsertEvidenceLogs(listOf(WordEvidenceLogEntity(logId,word,sessionId,level,text,timestamp)))
            }
        }
    }
}
