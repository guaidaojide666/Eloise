package com.eloise.app.core

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.eloise.app.core.learning.*
import com.eloise.app.core.storage.ConversationStudyStore
import java.io.File
import java.time.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationStudyTest {
    @get:Rule val temp = TemporaryFolder()
    private class Fixture(start: String = "2026-11-21T12:00:00Z") {
        var mono = 0L
        val wall = Instant.parse(start).toEpochMilli()
        val clock = ConversationStudyClock({ mono }, { wall + mono }, { ZoneOffset.UTC })
        fun advance(ms: Long): List<StudyTimeSlice> { mono += ms; return clock.tick() }
    }

    @Test fun openingChatDoesNotStartTimerAndIdleStopsAtOneMinute() {
        val f = Fixture()
        f.clock.update(foreground = true, chatVisible = true)
        assertTrue(f.advance(90_000).isEmpty())
        f.clock.update(chatActivity = true)
        assertEquals(60_000L, f.advance(90_000).sumOf { it.millis })
        assertTrue(f.advance(10_000).isEmpty())
    }

    @Test fun leavingPageOrBackgroundingPausesAndDoesNotResumeOldAllowance() {
        val f = Fixture()
        f.clock.update(foreground = true, chatVisible = true, chatActivity = true)
        f.mono += 3_000
        assertEquals(3_000L, f.clock.update(chatVisible = false).sumOf { it.millis })
        assertTrue(f.advance(20_000).isEmpty())
        f.clock.update(chatVisible = true)
        assertTrue(f.advance(10_000).isEmpty())
        f.clock.update(chatActivity = true)
        f.mono += 2_000
        assertEquals(2_000L, f.clock.update(foreground = false).sumOf { it.millis })
        assertTrue(f.advance(30_000).isEmpty())
    }

    @Test fun longProcessingAndSpeechCountUntilCompletionThenIdleExpires() {
        val f = Fixture()
        f.clock.update(foreground = true, chatVisible = true, chatBusy = true)
        assertEquals(120_000L, f.advance(120_000).sumOf { it.millis })
        f.clock.update(chatBusy = false)
        assertEquals(60_000L, f.advance(90_000).sumOf { it.millis })
    }

    @Test fun activeCallCountsWithoutDoubleCountingChatAndPausesInBackground() {
        val f = Fixture()
        f.clock.update(foreground = true, chatVisible = true, callActive = true, chatBusy = true)
        assertEquals(100_000L, f.advance(100_000).sumOf { it.millis })
        f.clock.update(foreground = false)
        assertTrue(f.advance(100_000).isEmpty())
        f.clock.update(foreground = true, callActive = false, chatVisible = false, chatBusy = false)
        assertTrue(f.advance(100_000).isEmpty())
    }

    @Test fun midnightSplitsDaysAndWallClockChangesDoNotInflateElapsedTime() {
        val f = Fixture("2026-11-21T23:59:58Z")
        f.clock.update(foreground = true, callActive = true)
        val slices = f.advance(5_000)
        assertEquals(listOf(StudyTimeSlice(LocalDate.of(2026,11,21),2_000), StudyTimeSlice(LocalDate.of(2026,11,22),3_000)), slices)
        var mono = 0L
        var wall = Instant.parse("2026-11-21T12:00:00Z").toEpochMilli()
        val clock = ConversationStudyClock({mono},{wall},{ZoneOffset.UTC})
        clock.update(foreground=true,callActive=true)
        mono += 1_000; wall += 86_400_000
        assertEquals(1_000L,clock.tick().sumOf { it.millis })
        assertTrue(clock.tick().isEmpty())
    }

    @Test fun durationFormattingKeepsSecondsAndDoesNotWrapHours() {
        assertEquals("0 秒",formatStudyDuration(-1))
        assertEquals("59 秒",formatStudyDuration(59_999))
        assertEquals("2 分钟 3 秒",formatStudyDuration(123_000))
        assertEquals("27 小时 2 分钟",formatStudyDuration((27*3600L+120)*1000))
    }

    @Test fun persistedTotalsSurviveReopeningAndDaysStaySeparate() = runBlocking {
        val file = File(temp.newFolder(),"study.preferences_pb")
        val day = LocalDate.of(2026,11,21)
        val scope = CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val store = ConversationStudyStore(PreferenceDataStoreFactory.create(scope=scope,produceFile={file}))
        try {
            store.add(listOf(StudyTimeSlice(day,3_000), StudyTimeSlice(day,4_000), StudyTimeSlice(day.plusDays(1),5_000)))
            store.add(listOf(StudyTimeSlice(day,-7_000)))
            assertEquals(12_000L,store.time.first().totalMs)
        } finally { scope.coroutineContext.job.cancelAndJoin() }
        val reopenedScope = CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val reopened = ConversationStudyStore(PreferenceDataStoreFactory.create(scope=reopenedScope,produceFile={file})).time.first()
            assertEquals(12_000L,reopened.totalMs)
            assertEquals(7_000L,reopened.todayMs(day)); assertEquals(5_000L,reopened.todayMs(day.plusDays(1)))
            assertEquals(0L,reopened.todayMs(day.plusDays(2)))
        } finally { reopenedScope.coroutineContext.job.cancelAndJoin() }
    }
}
