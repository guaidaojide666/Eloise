package com.eloise.app.core.storage

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import com.eloise.app.core.model.WordEvidenceLevel
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "vocabulary_words")
data class VocabularyWordEntity(
    @PrimaryKey val wordLower: String,
    val displayWord: String,
    val partOfSpeech: String,
    val chineseMeaning: String,
    val highestEvidence: WordEvidenceLevel = WordEvidenceLevel.SEEN_HEARD,
    val fsrsStability: Double = 0.0,
    val fsrsDifficulty: Double = 5.0,
    val nextReviewEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L
)

@Serializable
@Entity(tableName = "word_evidence_logs")
data class WordEvidenceLogEntity(
    @PrimaryKey val logId: String,
    val wordLower: String,
    val sessionId: String,
    val evidenceLevel: WordEvidenceLevel,
    val contextSentence: String,
    val recordedAtEpochMs: Long
)

@Serializable
@Entity(tableName = "favorite_sentences")
data class FavoriteSentenceEntity(
    @PrimaryKey val sentenceId: String,
    val englishText: String,
    val chineseTranslation: String,
    val sourceMode: String,
    val createdAtEpochMs: Long
)

@Serializable
@Entity(tableName = "memory_entries")
data class MemoryEntryEntity(
    @PrimaryKey val memoryId: String,
    /** VERIFIED_FACT, HYPOTHESIS, EPISODE_SUMMARY */
    val memoryTier: String,
    val content: String,
    val confidence: Float = 1.0f,
    val updatedAtEpochMs: Long
)

@Dao
interface LearningAssetDao {
    @Query("SELECT * FROM memory_entries ORDER BY updatedAtEpochMs DESC")
    fun observeMemories(): Flow<List<MemoryEntryEntity>>
    @Query("SELECT * FROM memory_entries WHERE memoryId = :id")
    suspend fun getMemory(id: String): MemoryEntryEntity?
    @Query("DELETE FROM memory_entries WHERE memoryId = :id")
    suspend fun deleteMemory(id: String)
    @Query("SELECT * FROM vocabulary_words ORDER BY updatedAtEpochMs DESC")
    fun observeWords(): Flow<List<VocabularyWordEntity>>
    @Query("SELECT * FROM favorite_sentences ORDER BY createdAtEpochMs DESC")
    fun observeSentences(): Flow<List<FavoriteSentenceEntity>>
    @Query("SELECT * FROM favorite_sentences WHERE sentenceId=:id")
    suspend fun getSentence(id:String):FavoriteSentenceEntity?
    @Query("SELECT * FROM word_evidence_logs ORDER BY recordedAtEpochMs DESC")
    fun observeEvidence(): Flow<List<WordEvidenceLogEntity>>
    @Query("SELECT * FROM vocabulary_words WHERE wordLower = :word")
    suspend fun getWord(word: String): VocabularyWordEntity?
    @Query("DELETE FROM vocabulary_words WHERE wordLower = :word")
    suspend fun deleteWord(word: String)
    @Query("DELETE FROM word_evidence_logs WHERE wordLower = :word")
    suspend fun deleteEvidence(word: String)
    @Query("DELETE FROM favorite_sentences WHERE sentenceId = :id")
    suspend fun deleteSentence(id: String)
    @Query("SELECT * FROM vocabulary_words ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllWords(): List<VocabularyWordEntity>
    @Query("SELECT wordLower FROM vocabulary_words WHERE nextReviewEpochMs <= :now ORDER BY nextReviewEpochMs ASC, updatedAtEpochMs ASC, wordLower ASC LIMIT 30")
    suspend fun getDueWords(now:Long):List<String>

    @Query("SELECT * FROM word_evidence_logs ORDER BY recordedAtEpochMs DESC")
    suspend fun getAllEvidenceLogs(): List<WordEvidenceLogEntity>

    @Query("SELECT * FROM favorite_sentences ORDER BY createdAtEpochMs DESC")
    suspend fun getAllFavoriteSentences(): List<FavoriteSentenceEntity>

    @Query("SELECT * FROM memory_entries ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllMemories(): List<MemoryEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWords(items: List<VocabularyWordEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEvidenceLogs(items: List<WordEvidenceLogEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFavoriteSentences(items: List<FavoriteSentenceEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemories(items: List<MemoryEntryEntity>)

    @Query("DELETE FROM vocabulary_words")
    suspend fun clearWords()

    @Query("DELETE FROM word_evidence_logs")
    suspend fun clearEvidenceLogs()

    @Query("DELETE FROM favorite_sentences")
    suspend fun clearFavoriteSentences()

    @Query("DELETE FROM memory_entries")
    suspend fun clearMemories()
}

@Database(
    entities = [
        VocabularyWordEntity::class,
        WordEvidenceLogEntity::class,
        FavoriteSentenceEntity::class,
        MemoryEntryEntity::class,
        WordReviewEntity::class,
        LessonReportEntity::class,
        SentencePracticeEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class EloiseDatabase : RoomDatabase() {
    abstract fun learningAssetDao(): LearningAssetDao
    abstract fun reviewDao(): WordReviewDao
    abstract fun lessonReportDao():LessonReportDao
    abstract fun sentencePracticeDao():SentencePracticeDao

    companion object {
        val MIGRATION_3_4 = object:Migration(3,4) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS sentence_practices (practiceId TEXT NOT NULL, sentenceId TEXT NOT NULL, referenceText TEXT NOT NULL, mode TEXT NOT NULL, recognizedText TEXT NOT NULL, durationMs INTEGER NOT NULL, speechMs INTEGER NOT NULL, referenceUsedInWindow INTEGER NOT NULL, practicedAtEpochMs INTEGER NOT NULL, accuracy INTEGER, accuracyModel TEXT, PRIMARY KEY(practiceId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sentence_practices_sentenceId ON sentence_practices (sentenceId)")
            }
        }
        val MIGRATION_2_3 = object:Migration(2,3) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS lesson_reports (reportId TEXT NOT NULL, title TEXT NOT NULL, finishedAtEpochMs INTEGER NOT NULL, reportJson TEXT NOT NULL, PRIMARY KEY(reportId))")
            }
        }
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS word_reviews (reviewId TEXT NOT NULL, wordLower TEXT NOT NULL, rating INTEGER NOT NULL, reviewedAtEpochMs INTEGER NOT NULL, stability REAL NOT NULL, difficulty REAL NOT NULL, nextReviewEpochMs INTEGER NOT NULL, PRIMARY KEY(reviewId))")
            }
        }
        fun build(context: Context): EloiseDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                EloiseDatabase::class.java,
                "eloise_learning.db"
            ).addMigrations(MIGRATION_1_2,MIGRATION_2_3,MIGRATION_3_4).build()
        }
    }
}

@Serializable
data class LearningBackupPayload(
    val words: List<VocabularyWordEntity> = emptyList(),
    val evidenceLogs: List<WordEvidenceLogEntity> = emptyList(),
    val favoriteSentences: List<FavoriteSentenceEntity> = emptyList(),
    val memories: List<MemoryEntryEntity> = emptyList(),
    val reviews: List<WordReviewEntity> = emptyList(),
    val lessonReports:List<LessonReportEntity> = emptyList(),
    val sentencePractices:List<SentencePracticeEntity> = emptyList()
)

@Serializable
data class LearningBackupEnvelope(
    val format: String = EXPECTED_FORMAT,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val payloadSha256: String,
    val payload: LearningBackupPayload
) {
    companion object {
        const val EXPECTED_FORMAT = "eloise.learning.backup"
        const val CURRENT_SCHEMA_VERSION = 4
    }
}

interface TransactionalLearningStore {
    suspend fun readPayload(): LearningBackupPayload
    suspend fun replaceAllAtomically(payload: LearningBackupPayload)
}

class RoomTransactionalLearningStore(
    private val db: EloiseDatabase,private val legacyMemoryOwner:(()->String)?=null
) : TransactionalLearningStore {
    private val dao = db.learningAssetDao()

    override suspend fun readPayload(): LearningBackupPayload = db.withTransaction { LearningBackupPayload(
        words = dao.getAllWords(),
        evidenceLogs = dao.getAllEvidenceLogs(),
        favoriteSentences = dao.getAllFavoriteSentences(),
        memories = dao.getAllMemories(),
        reviews = db.reviewDao().getAll(),
        lessonReports = db.lessonReportDao().getAll(),
        sentencePractices = db.sentencePracticeDao().getAll()
    ) }

    override suspend fun replaceAllAtomically(payload: LearningBackupPayload) {
        validateSentencePractices(payload)
        db.withTransaction {
            db.sentencePracticeDao().clear()
            db.lessonReportDao().clear()
            db.reviewDao().clear()
            dao.clearEvidenceLogs()
            dao.clearWords()
            dao.clearFavoriteSentences()
            dao.clearMemories()

            if (payload.words.isNotEmpty()) dao.upsertWords(payload.words)
            if (payload.evidenceLogs.isNotEmpty()) dao.upsertEvidenceLogs(payload.evidenceLogs)
            if (payload.favoriteSentences.isNotEmpty()) dao.upsertFavoriteSentences(payload.favoriteSentences)
            if (payload.memories.isNotEmpty()) dao.upsertMemories(payload.memories.map{entry->
                val owner=legacyMemoryOwner?.invoke()
                if(owner!=null && !com.eloise.app.core.learning.CompanionMemory.tagged(entry.memoryId))entry.copy(memoryId=com.eloise.app.core.learning.CompanionMemory.id(owner,entry.memoryId)) else entry
            })
            if (payload.reviews.isNotEmpty()) db.reviewDao().insertAll(payload.reviews)
            if (payload.lessonReports.isNotEmpty()) db.lessonReportDao().upsert(payload.lessonReports)
            if (payload.sentencePractices.isNotEmpty()) db.sentencePracticeDao().insert(payload.sentencePractices)
        }
    }
}

/**
 * Split-track learning data backup & atomic single-transaction restore manager.
 * Guarantees:
 * 1. API keys / provider credentials NEVER enter learning backup files.
 * 2. Schema version & SHA-256 checksum are verified BEFORE touching local storage.
 * 3. Any mid-restore failure rolls back cleanly without corrupting existing data.
 */
class BackupManager(
    private val store: TransactionalLearningStore,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() }
) {
    suspend fun exportBackupJson(): String {
        val payload = store.readPayload()
        validateSentencePractices(payload)
        val canonicalPayloadJson = EloiseJson.instance.encodeToString(
            LearningBackupPayload.serializer(),
            payload
        )
        require(!SECRET_LEAK_REGEX.containsMatchIn(canonicalPayloadJson)) {
            "安全拦截：检测到疑似 API Key 字符串出现在学习备份载荷中"
        }
        val envelope = LearningBackupEnvelope(
            exportedAtEpochMs = nowEpochMs(),
            payloadSha256 = Hashing.sha256Hex(canonicalPayloadJson),
            payload = payload
        )
        return EloiseJson.pretty.encodeToString(LearningBackupEnvelope.serializer(), envelope)
    }

    fun validate(rawBackupJson: String): LearningBackupPayload {
        require(rawBackupJson.isNotBlank()) { "备份内容为空" }
        val envelope = EloiseJson.instance.decodeFromString(
            LearningBackupEnvelope.serializer(),
            rawBackupJson
        )
        require(envelope.format == LearningBackupEnvelope.EXPECTED_FORMAT) {
            "备份格式不匹配: ${envelope.format}"
        }
        require(envelope.schemaVersion in 1..LearningBackupEnvelope.CURRENT_SCHEMA_VERSION) {
            "不支持的备份 Schema 版本: ${envelope.schemaVersion} (当前最高支持 ${LearningBackupEnvelope.CURRENT_SCHEMA_VERSION})"
        }
        require(envelope.schemaVersion != 1 || envelope.payload.reviews.isEmpty()) { "旧版备份包含未校验的复习记录" }
        require(envelope.schemaVersion >= 3 || envelope.payload.lessonReports.isEmpty()){ "旧版备份包含未校验的课程结算" }
        require(envelope.schemaVersion >= 4 || envelope.payload.sentencePractices.isEmpty()){ "旧版备份包含未校验的收藏句练习" }
        val payloadElement = EloiseJson.instance.encodeToJsonElement(LearningBackupPayload.serializer(), envelope.payload).jsonObject
        val canonicalPayloadJson = EloiseJson.instance.encodeToString(JsonElement.serializer(),
            JsonObject(payloadElement.filterKeys { key -> (envelope.schemaVersion>=2 || key!="reviews") && (envelope.schemaVersion>=3 || key!="lessonReports") && (envelope.schemaVersion>=4 || key!="sentencePractices") }))
        val computedHash = Hashing.sha256Hex(canonicalPayloadJson)
        require(!SECRET_LEAK_REGEX.containsMatchIn(canonicalPayloadJson)) { "备份中包含疑似 API Key，不能导入学习数据" }
        require(computedHash.equals(envelope.payloadSha256, ignoreCase = true)) {
            "备份文件完整性校验失败 (SHA-256 不一致，文件可能已损坏)"
        }

        validateSentencePractices(envelope.payload)
        return envelope.payload
    }

    suspend fun validateAndRestore(rawBackupJson: String): Result<LearningBackupPayload> = try {
        val payload = validate(rawBackupJson)
        store.replaceAllAtomically(payload)
        Result.success(payload)
    } catch(cancelled: CancellationException) { throw cancelled }
      catch(error: Exception) { Result.failure(error) }

    companion object {
        private val SECRET_LEAK_REGEX = Regex("""\bsk-[A-Za-z0-9_-]{20,}\b""")
    }
}

private fun validateSentencePractices(payload:LearningBackupPayload) {
    require(payload.sentencePractices.size<=50_000 && payload.sentencePractices.map{it.practiceId}.distinct().size==payload.sentencePractices.size){"收藏句练习记录过多或重复"}
    val sentences=payload.favoriteSentences.associateBy{it.sentenceId}
    payload.sentencePractices.forEach{record->record.validate();require(sentences[record.sentenceId]?.englishText==record.referenceText){"收藏句练习缺少对应原句"}}
}
