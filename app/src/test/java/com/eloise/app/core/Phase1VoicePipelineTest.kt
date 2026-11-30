package com.eloise.app.core

import com.eloise.app.core.model.CommunicationPreferences
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.pipeline.BoundedAudioQueue
import com.eloise.app.core.pipeline.PcmQueueItem
import com.eloise.app.core.pipeline.ReplyGuard
import com.eloise.app.core.pipeline.SentenceChunker
import com.eloise.app.core.pipeline.TurnLifecycle
import com.eloise.app.core.provider.ChatMessage
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.provider.ChatStreamEvent
import com.eloise.app.core.provider.ChatStreamRequest
import com.eloise.app.core.provider.DeepSeekChatAdapter
import com.eloise.app.core.provider.DeepSeekTtsAdapter
import com.eloise.app.core.provider.TtsStreamChunk
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1VoicePipelineTest {

    @Test
    fun sentenceChunker_preservesAbbreviationsAndDecimalsWhileSplittingSentencesQuickly() = runTest {
        val chunker = SentenceChunker(
            minFirstChunkChars = 16,
            minSubsequentChunkChars = 20,
            maxUnbrokenClauseChars = 65
        )

        val stream = flowOf(
            ChatStreamEvent.TextDelta("Mr. "),
            ChatStreamEvent.TextDelta("Smith met Dr. "),
            ChatStreamEvent.TextDelta("Lee at 3.14 p.m. "),
            ChatStreamEvent.TextDelta("today. "),
            ChatStreamEvent.TextDelta("They talked about snacks, "),
            ChatStreamEvent.TextDelta("popcorn, and family movies on the couch!"),
            ChatStreamEvent.Completed("stop")
        )

        val chunks = chunker.chunkTokenStream(stream).toList()
        assertEquals(
            listOf(
                "Mr. Smith met Dr. Lee at 3.14 p.m. today.",
                "They talked about snacks, popcorn, and family movies on the couch!"
            ),
            chunks
        )

        // Verify tiny token deltas never split mid-word before punctuation arrives
        val fineGrainedStream = flowOf(
            ChatStreamEvent.TextDelta("Wel"),
            ChatStreamEvent.TextDelta("come "),
            ChatStreamEvent.TextDelta("back "),
            ChatStreamEvent.TextDelta("to "),
            ChatStreamEvent.TextDelta("cam"),
            ChatStreamEvent.TextDelta("pus, "),
            ChatStreamEvent.TextDelta("Sie"),
            ChatStreamEvent.TextDelta("na!"),
            ChatStreamEvent.Completed("stop")
        )
        assertEquals(
            listOf("Welcome back to campus, Siena!"),
            chunker.chunkTokenStream(fineGrainedStream).toList()
        )
    }

    @Test
    fun replyGuard_removesTrailingQuestionsWhenNoTrailingQuestionsIsEnabled() = runTest {
        val prefs = CommunicationPreferences(noTrailingQuestions = true, conciseReplies = false)
        val input = flowOf(
            "Watching a movie on the couch with popcorn sounds super cozy.",
            "What kind of snacks do you usually buy?"
        )
        val output = ReplyGuard.filterSentenceChunks(input, prefs).toList()
        assertEquals(
            listOf("Watching a movie on the couch with popcorn sounds super cozy."),
            output
        )

        // When LLM outputs ONLY a single question, ReplyGuard converts it into a non-interrogative statement
        val singleQuestionOutput = ReplyGuard.filterSentenceChunks(
            flowOf("What movie did you watch last night?"),
            prefs
        ).toList()
        assertEquals(1, singleQuestionOutput.size)
        assertFalse(singleQuestionOutput.single().endsWith("?"))
    }

    @Test
    fun deepSeekChatAdapter_streamsSseDeltasCleanly() = runTest {
        val server = MockWebServer()
        val sseBody = buildString {
            appendLine(": keep-alive")
            appendLine("""data: {"id":"1","choices":[{"delta":{"role":"assistant","content":"Hi Siena! "},"finish_reason":null}]}""")
            appendLine()
            appendLine("""data: {"id":"1","choices":[{"delta":{"content":"Welcome back."},"finish_reason":"stop"}]}""")
            appendLine("data: [DONE]")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )
        server.start()
        try {
            val adapter = DeepSeekChatAdapter(
                httpClient = OkHttpClient(),
                baseUrlProvider = { server.url("/").toString() },
                apiKeyProvider = { "sk-test-sse-key-123456" }
            )
            val events = adapter.streamChat(
                ChatStreamRequest(
                    model = "deepseek-chat",
                    messages = listOf(ChatMessage(ChatRole.USER, "Hello"))
                )
            ).toList()

            val text = events.filterIsInstance<ChatStreamEvent.TextDelta>().joinToString("") { it.delta }
            assertEquals("Hi Siena! Welcome back.", text)
            assertTrue(events.last() is ChatStreamEvent.Completed)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deepSeekTtsAdapter_streamsWebSocketOddByteFramesIntoAligned24kPcm() = runTest {
        val expectedSamples = shortArrayOf(500, -500, 12000, -12000, 3100)
        val rawPcmBytes = ByteBuffer.allocate(expectedSamples.size * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply { expectedSamples.forEach { putShort(it) } }
            .array()

        val receivedClientMessages = CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    receivedClientMessages.add(text)
                    if (text.contains("finish_text")) {
                        // Send 10 bytes split into odd-length binary frames: 3 bytes + 4 bytes + 3 bytes
                        webSocket.send(rawPcmBytes.copyOfRange(0, 3).toByteString())
                        webSocket.send(rawPcmBytes.copyOfRange(3, 7).toByteString())
                        webSocket.send(rawPcmBytes.copyOfRange(7, 10).toByteString())
                        webSocket.send("""{"event":"finish","code":"success","message":"ok"}""")
                        webSocket.close(1000, "server_done")
                    }
                }

                override fun onOpen(webSocket: WebSocket, response: Response) = Unit
            })
        )
        server.start()
        val cacheDir = Files.createTempDirectory("tts_cache_test").toFile()
        try {
            val adapter = DeepSeekTtsAdapter(
                httpClient = OkHttpClient(),
                baseUrlProvider = { server.url("/").toString() },
                apiKeyProvider = { "sk-test-ws-key-123456" },
                cacheDir = cacheDir
            )

            val chunks = adapter.streamDialoguePcm(
                textChunks = flowOf("Hello Siena!", "How was your day?"),
                voiceId = "stella"
            ).toList()

            val pcmFrames = chunks.filterIsInstance<TtsStreamChunk.PcmFrame>()
            assertTrue(pcmFrames.isNotEmpty())
            assertTrue(pcmFrames.all { it.format == PcmAudioFormat.DEEPSEEK_TTS_PCM_24K })
            assertTrue(pcmFrames.all { it.pcmBytes.size % 2 == 0 })

            val joined = java.io.ByteArrayOutputStream()
            pcmFrames.forEach { joined.write(it.pcmBytes) }
            assertArrayEquals(rawPcmBytes, joined.toByteArray())

            assertEquals(3, receivedClientMessages.size)
            assertTrue(receivedClientMessages.last().contains("finish_text"))
        } finally {
            server.shutdown()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun turnLifecycle_invalidatesSupersededTurnsAndDropsStaleQueueItems() = runTest {
        val queue = BoundedAudioQueue(maxBufferedDurationMs = 5_000L)
        var interruptCount = 0
        val lifecycle = TurnLifecycle(
            parentScope = backgroundScope,
            audioQueue = queue,
            onInterruptAudio = { interruptCount++ }
        )

        val turn1 = lifecycle.startNewTurn("turn_1")
        assertTrue(turn1.isCurrent())
        assertTrue(
            queue.offerBlocking(
                PcmQueueItem(
                    generationId = turn1.generationId,
                    pcmBytes = ByteArray(4800),
                    format = PcmAudioFormat.DEEPSEEK_TTS_PCM_24K
                )
            )
        )
        assertEquals(100L, queue.currentBufferedDurationMs())

        // Starting turn 2 immediately invalidates turn 1 and clears turn 1's queued audio
        val turn2 = lifecycle.startNewTurn("turn_2")
        assertFalse(turn1.isCurrent())
        assertTrue(turn2.isCurrent())
        assertEquals(0L, queue.currentBufferedDurationMs())

        // Late audio callback from turn 1 must be rejected
        assertFalse(
            queue.offerBlocking(
                PcmQueueItem(
                    generationId = turn1.generationId,
                    pcmBytes = ByteArray(4800),
                    format = PcmAudioFormat.DEEPSEEK_TTS_PCM_24K
                )
            )
        )
        assertNull(queue.pollBlocking(turn1.generationId, timeoutMs = 5L))
        assertEquals(2, interruptCount)
    }
}
