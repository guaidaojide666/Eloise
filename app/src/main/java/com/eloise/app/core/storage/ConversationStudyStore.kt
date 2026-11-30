package com.eloise.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.eloise.app.core.learning.StudyTimeSlice
import java.time.LocalDate
import kotlinx.coroutines.flow.map

private val Context.conversationStudyDataStore by preferencesDataStore(name = "conversation_study")

data class ConversationStudyTime(val totalMs: Long = 0, val days: Map<LocalDate, Long> = emptyMap()) {
    fun todayMs(day: LocalDate = LocalDate.now()) = days[day] ?: 0L
}

class ConversationStudyStore(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.conversationStudyDataStore)

    val time = dataStore.data.map { prefs ->
        ConversationStudyTime(prefs[TOTAL] ?: 0, prefs.asMap().mapNotNull { (key, value) ->
            if (!key.name.startsWith("day_")) null else {
                val day = runCatching { LocalDate.parse(key.name.removePrefix("day_")) }.getOrNull()
                if (day != null && value is Long) day to value else null
            }
        }.toMap())
    }

    suspend fun add(slices: List<StudyTimeSlice>) {
        val valid = slices.filter { it.millis > 0 }
        if (valid.isEmpty()) return
        dataStore.edit { prefs ->
            prefs[TOTAL] = (prefs[TOTAL] ?: 0) + valid.sumOf { it.millis }
            valid.groupBy { it.day }.forEach { (day, entries) ->
                val key = longPreferencesKey("day_$day")
                prefs[key] = (prefs[key] ?: 0) + entries.sumOf { it.millis }
            }
        }
    }

    private companion object { val TOTAL = longPreferencesKey("total_ms") }
}
