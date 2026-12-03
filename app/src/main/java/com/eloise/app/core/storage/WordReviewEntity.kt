package com.eloise.app.core.storage

import androidx.room.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "word_reviews")
data class WordReviewEntity(@PrimaryKey val reviewId: String, val wordLower: String, val rating: Int,
    val reviewedAtEpochMs: Long, val stability: Double, val difficulty: Double, val nextReviewEpochMs: Long)

@Dao
interface WordReviewDao {
    @Query("SELECT * FROM word_reviews ORDER BY reviewedAtEpochMs DESC")
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<WordReviewEntity>>
    @Query("SELECT * FROM word_reviews ORDER BY reviewedAtEpochMs DESC")
    suspend fun getAll(): List<WordReviewEntity>
    @Query("SELECT * FROM word_reviews WHERE reviewId = :id LIMIT 1")
    suspend fun get(id: String): WordReviewEntity?
    @Query("SELECT MAX(reviewedAtEpochMs) FROM word_reviews WHERE wordLower = :word")
    suspend fun lastReview(word: String): Long?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(reviews: List<WordReviewEntity>)
    @Query("DELETE FROM word_reviews") suspend fun clear()
    @Query("DELETE FROM word_reviews WHERE wordLower = :word") suspend fun deleteWord(word: String)
}
