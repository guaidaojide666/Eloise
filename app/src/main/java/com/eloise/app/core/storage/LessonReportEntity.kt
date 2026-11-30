package com.eloise.app.core.storage

import androidx.room.*
import com.eloise.app.core.learning.LessonReport
import com.eloise.app.core.serialization.EloiseJson
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName="lesson_reports")
data class LessonReportEntity(@PrimaryKey val reportId:String,val title:String,val finishedAtEpochMs:Long,val reportJson:String) {
    fun report():LessonReport=EloiseJson.instance.decodeFromString(LessonReport.serializer(),reportJson)
    companion object {
        fun from(report:LessonReport)=LessonReportEntity(report.id,report.plan.title,report.finishedAt,
            EloiseJson.instance.encodeToString(LessonReport.serializer(),report))
    }
}
@Dao
interface LessonReportDao {
    @Query("SELECT * FROM lesson_reports ORDER BY finishedAtEpochMs DESC") fun observeAll():Flow<List<LessonReportEntity>>
    @Query("SELECT * FROM lesson_reports ORDER BY finishedAtEpochMs DESC") suspend fun getAll():List<LessonReportEntity>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun upsert(reports:List<LessonReportEntity>)
    @Query("DELETE FROM lesson_reports") suspend fun clear()
    @Query("DELETE FROM lesson_reports WHERE reportId=:id") suspend fun delete(id:String)
}
