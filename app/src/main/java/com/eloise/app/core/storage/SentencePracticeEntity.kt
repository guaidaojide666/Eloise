package com.eloise.app.core.storage

import androidx.room.*
import com.eloise.app.core.learning.FavoritePracticeRules
import com.eloise.app.core.learning.SentencePracticeMode
import com.eloise.app.core.serialization.Hashing
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName="sentence_practices",indices=[Index("sentenceId")])
data class SentencePracticeEntity(@PrimaryKey val practiceId:String,val sentenceId:String,val referenceText:String,
    val mode:SentencePracticeMode,val recognizedText:String,val durationMs:Long,val speechMs:Int,
    val referenceUsedInWindow:Boolean,val practicedAtEpochMs:Long,val accuracy:Int?=null,val accuracyModel:String?=null) {
    fun validate()=apply {
        UUID.fromString(practiceId)
        require(sentenceId==Hashing.sha256Hex(referenceText) && FavoritePracticeRules.eligible(referenceText))
        require(FavoritePracticeRules.recognizedEnglish(recognizedText,if(mode==SentencePracticeMode.RETELL)3 else 1))
        require(mode!=SentencePracticeMode.READ || FavoritePracticeRules.readMatches(referenceText,recognizedText))
        require(durationMs in 400..31_000 && speechMs in 300..durationMs.toInt() && practicedAtEpochMs>=0)
        require((accuracy==null)==(accuracyModel==null) && (accuracy==null || (mode==SentencePracticeMode.READ && accuracy in 0..100)))
        require(accuracyModel==null || accuracyModel.length in 1..300)
    }
}

@Dao interface SentencePracticeDao {
    @Query("SELECT * FROM sentence_practices ORDER BY practicedAtEpochMs DESC") fun observeAll():Flow<List<SentencePracticeEntity>>
    @Query("SELECT * FROM sentence_practices ORDER BY practicedAtEpochMs DESC") suspend fun getAll():List<SentencePracticeEntity>
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun insert(records:List<SentencePracticeEntity>)
    @Query("DELETE FROM sentence_practices WHERE sentenceId=:id") suspend fun deleteSentence(id:String)
    @Query("DELETE FROM sentence_practices") suspend fun clear()
}
