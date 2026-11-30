package com.eloise.app.core.learning

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class StudyTimeSlice(val day: LocalDate, val millis: Long)

/** Monotonic elapsed time; wall time is used only to allocate time to calendar days. */
class ConversationStudyClock(
    private val monotonicMs: () -> Long,
    private val epochMs: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val idleTimeoutMs: Long = 60_000L
) {
    private var previous = monotonicMs()
    private var foreground = false
    private var chatVisible = false
    private var callActive = false
    private var chatBusy = false
    private var engagedUntil = Long.MIN_VALUE

    fun update(
        foreground: Boolean = this.foreground,
        chatVisible: Boolean = this.chatVisible,
        callActive: Boolean = this.callActive,
        chatBusy: Boolean = this.chatBusy,
        chatActivity: Boolean = false
    ): List<StudyTimeSlice> {
        val now = monotonicMs()
        val slices = settle(now)
        // Returning to the page must not resume an old idle allowance.
        if (!foreground || !chatVisible) engagedUntil = Long.MIN_VALUE
        this.foreground = foreground
        this.chatVisible = chatVisible
        this.callActive = callActive
        this.chatBusy = chatBusy
        if (foreground && chatVisible && (chatActivity || chatBusy)) engagedUntil = now + idleTimeoutMs
        return slices
    }

    fun tick(): List<StudyTimeSlice> {
        val now = monotonicMs()
        val slices = settle(now)
        if (foreground && chatVisible && chatBusy) engagedUntil = now + idleTimeoutMs
        return slices
    }

    private fun settle(now: Long): List<StudyTimeSlice> {
        val start = previous
        previous = now
        if (!foreground || now <= start) return emptyList()
        val end = when {
            callActive || (chatVisible && chatBusy) -> now
            chatVisible -> minOf(now, engagedUntil)
            else -> start
        }
        if (end <= start) return emptyList()
        val result = mutableListOf<StudyTimeSlice>()
        val zoneId = zone()
        var cursor = epochMs() - (now - start)
        val limit = cursor + (end - start)
        while (cursor < limit) {
            val day = Instant.ofEpochMilli(cursor).atZone(zoneId).toLocalDate()
            val nextDay = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val until = minOf(limit, nextDay)
            result += StudyTimeSlice(day, until - cursor)
            cursor = until
        }
        return result
    }
}

fun formatStudyDuration(millis: Long): String {
    val seconds = millis.coerceAtLeast(0) / 1000
    return when {
        seconds >= 3600 -> "${seconds / 3600} 小时 ${seconds / 60 % 60} 分钟"
        seconds >= 60 -> "${seconds / 60} 分钟 ${seconds % 60} 秒"
        else -> "$seconds 秒"
    }
}
