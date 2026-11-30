package com.eloise.app.core.pipeline

import com.eloise.app.core.model.CommunicationPreferences
import com.eloise.app.core.provider.ChatStreamEvent
import java.text.BreakIterator
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Streaming English/Bilingual sentence chunker built on [BreakIterator] plus an explicit
 * abbreviation & decimal guard and prosodic clause fallback so TTS gets the first speakable
 * phrase quickly without splitting "Mr. Smith", "Dr. Lee", "e.g.", or "3.14".
 */
class SentenceChunker(
    private val minFirstChunkChars: Int = 18,
    private val minSubsequentChunkChars: Int = 28,
    private val maxUnbrokenClauseChars: Int = 72
) {
    fun chunkTokenStream(events: Flow<ChatStreamEvent>): Flow<String> = flow {
        val pending = StringBuilder()
        var emittedAnyChunk = false

        events.collect { event ->
            when (event) {
                is ChatStreamEvent.TextDelta -> {
                    pending.append(event.delta)
                    while (true) {
                        val minLen = if (emittedAnyChunk) minSubsequentChunkChars else minFirstChunkChars
                        val splitEnd = findNextSafeSplitEnd(pending.toString(), minLen) ?: break
                        val extracted = pending.substring(0, splitEnd).trim()
                        pending.delete(0, splitEnd)
                        if (extracted.isNotEmpty()) {
                            emittedAnyChunk = true
                            emit(extracted)
                        }
                    }
                }
                is ChatStreamEvent.Completed -> {
                    val tail = pending.toString().trim()
                    pending.clear()
                    if (tail.isNotEmpty()) {
                        emit(tail)
                    }
                }
            }
        }

        val leftover = pending.toString().trim()
        if (leftover.isNotEmpty()) {
            emit(leftover)
        }
    }

    internal fun findNextSafeSplitEnd(buffer: String, minChars: Int): Int? {
        if (buffer.length < minChars) return null

        val iterator = BreakIterator.getSentenceInstance(Locale.US)
        iterator.setText(buffer)
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val trimmedSegment = buffer.substring(start, end).trimEnd()
            val lastChar = trimmedSegment.lastOrNull()
            val isTerminalPunctuation = lastChar != null && lastChar in TERMINAL_PUNCTUATION
            // '.' requires at least one trailing character in buffer so "3." or "Dr." at stream tail
            // waits for the next token; '!', '?', '。', '！', '？', '\n' are immediately complete.
            val hasSufficientContext = lastChar != '.' || end < buffer.length || buffer.endsWith('\n')

            if (end >= minChars &&
                isTerminalPunctuation &&
                hasSufficientContext &&
                !endsWithAbbreviationOrDecimal(buffer, start, end)
            ) {
                return end
            }
            start = end
            end = iterator.next()
        }

        // Prosodic clause fallback when a long sentence has no terminal period yet
        if (buffer.length >= maxUnbrokenClauseChars) {
            for (i in minChars until buffer.length - 1) {
                val ch = buffer[i]
                val next = buffer[i + 1]
                if ((ch == ',' || ch == ';' || ch == ':' || ch == '—' || ch == '，' || ch == '；') &&
                    (next.isWhitespace() || ch == '，' || ch == '；')
                ) {
                    return i + 1
                }
            }
        }

        return null
    }

    private fun endsWithAbbreviationOrDecimal(text: String, start: Int, end: Int): Boolean {
        val segment = text.substring(start, end).trimEnd()
        if (!segment.endsWith('.')) return false

        val tokenBeforeDot = segment.dropLast(1).takeLastWhile { it.isLetterOrDigit() || it == '.' }
        if (tokenBeforeDot.isEmpty()) return false

        // Single initial like "J." or "U.S."
        if (tokenBeforeDot.length == 1 && tokenBeforeDot[0].isUpperCase()) return true
        if (tokenBeforeDot.contains('.')) return true

        // Decimal number in progress e.g. "3.14" (if BreakIterator ever touched a dot after digits)
        if (tokenBeforeDot.all { it.isDigit() } && end < text.length && text[end].isDigit()) {
            return true
        }

        return tokenBeforeDot.lowercase(Locale.US) in COMMON_ABBREVIATIONS
    }

    companion object {
        private const val TERMINAL_PUNCTUATION = ".!?。！？\n"
        private val COMMON_ABBREVIATIONS = setOf(
            "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "ave", "blvd",
            "vs", "etc", "eg", "ie", "no", "fig", "jan", "feb", "mar", "apr",
            "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec"
        )
    }
}

/**
 * Post-generation conversation preference guard.
 * Ensures sticky preferences such as [CommunicationPreferences.noTrailingQuestions]
 * are honored before sentences reach TTS even when the LLM slips into habitual questioning.
 */
object ReplyGuard {
    fun filterSentenceChunks(
        chunks: Flow<String>,
        preferences: CommunicationPreferences
    ): Flow<String> = flow {
        if (!preferences.noTrailingQuestions && !preferences.conciseReplies) {
            chunks.collect { emit(it) }
            return@flow
        }

        var emittedSentenceCount = 0
        var hasEmittedStatement = false

        chunks.collect { rawChunk ->
            val cleaned = applyToChunk(
                chunk = rawChunk,
                preferences = preferences,
                alreadyHasStatement = hasEmittedStatement
            )
            if (cleaned.isNotBlank()) {
                if (!preferences.conciseReplies || emittedSentenceCount < 2) {
                    emittedSentenceCount++
                    if (!isPureQuestion(cleaned)) {
                        hasEmittedStatement = true
                    }
                    emit(cleaned)
                }
            }
        }
    }

    fun applyToChunk(
        chunk: String,
        preferences: CommunicationPreferences,
        alreadyHasStatement: Boolean
    ): String {
        val trimmed = chunk.trim()
        if (trimmed.isEmpty()) return ""
        if (!preferences.noTrailingQuestions) return trimmed

        if (isPureQuestion(trimmed)) {
            return if (alreadyHasStatement) {
                ""
            } else {
                rewritePureQuestionAsWarmStatement(trimmed)
            }
        }
        return trimmed
    }

    private fun isPureQuestion(text: String): Boolean {
        val t = text.trim()
        return t.endsWith('?') || t.endsWith('？')
    }

    private fun rewritePureQuestionAsWarmStatement(question: String): String {
        val stripped = question.trimEnd('?', '？', ' ').trim()
        return if (stripped.lowercase(Locale.US).startsWith("how about") ||
            stripped.lowercase(Locale.US).startsWith("what about") ||
            stripped.lowercase(Locale.US).startsWith("do you") ||
            stripped.lowercase(Locale.US).startsWith("can you") ||
            stripped.lowercase(Locale.US).startsWith("would you")
        ) {
            "I'd love to hear your thoughts whenever you feel like sharing."
        } else {
            "$stripped."
        }
    }
}
