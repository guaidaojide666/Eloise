package com.eloise.app.core.learning

import com.eloise.app.core.storage.ConversationStudyStore
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Called on the application's main dispatcher. Saves every five seconds and on leaving a page. */
class ConversationStudyRecorder(
    scope: CoroutineScope,
    store: ConversationStudyStore,
    private val clock: ConversationStudyClock
) {
    private val pending = mutableListOf<StudyTimeSlice>()
    private val writes = Channel<List<StudyTimeSlice>>(Channel.UNLIMITED)
    init {
        scope.launch {
            for (batch in writes) {
                while (true) {
                    try { store.add(batch); break }
                    catch (_: IOException) { delay(5_000) }
                }
            }
        }
        scope.launch {
            var ticks = 0
            while (true) {
                delay(1_000)
                pending += clock.tick()
                if (++ticks % 5 == 0) flush()
            }
        }
    }

    fun visibility(foreground: Boolean, chatVisible: Boolean) {
        pending += clock.update(foreground = foreground, chatVisible = chatVisible)
        flush()
    }

    fun activity(callActive: Boolean, chatBusy: Boolean, newUserTurn: Boolean) {
        pending += clock.update(callActive = callActive, chatBusy = chatBusy, chatActivity = newUserTurn)
    }

    private fun flush() {
        if (pending.isEmpty()) return
        val batch = pending.groupBy { it.day }.map { (day, entries) -> StudyTimeSlice(day, entries.sumOf { it.millis }) }
        writes.trySend(batch)
        pending.clear()
    }
}
