package com.eloise.app.core

import com.eloise.app.core.audio.PcmFrameAssembler
import com.eloise.app.core.model.WordEvidenceLevel
import com.eloise.app.core.provider.CapabilityBinding
import com.eloise.app.core.provider.CapabilityRoutingConfig
import com.eloise.app.core.provider.ModelPackArtifact
import com.eloise.app.core.provider.ModelPackManager
import com.eloise.app.core.provider.ModelPackSpec
import com.eloise.app.core.provider.ModelPackState
import com.eloise.app.core.provider.ProviderConnectionDraft
import com.eloise.app.core.provider.ProviderDraftVerifier
import com.eloise.app.core.provider.ProviderType
import com.eloise.app.core.provider.UrlNormalizer
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import com.eloise.app.core.storage.BackupManager
import com.eloise.app.core.storage.LearningBackupPayload
import com.eloise.app.core.storage.TransactionalLearningStore
import com.eloise.app.core.storage.VocabularyWordEntity
import com.eloise.app.core.telemetry.MonotonicClock
import com.eloise.app.core.telemetry.TurnTelemetryTracker
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase0FoundationTest {

    @Test
    fun urlNormalizer_fallsBackToProviderSpecificDefaultAndHandlesSuffixes() {
        assertEquals(
            "https://api.deepseek.com",
            UrlNormalizer.normalizeBaseUrl("   ", ProviderType.DEEPSEEK)
        )
        assertEquals(
            "https://api.openai.com/v1",
            UrlNormalizer.normalizeBaseUrl("", ProviderType.OPENAI_COMPATIBLE)
        )

        // Pasting full endpoint URL or missing scheme should normalize cleanly
        assertEquals(
            "https://api.deepseek.com/chat/completions",
            UrlNormalizer.resolveChatCompletionsUrl(
                "api.deepseek.com/chat/completions/",
                ProviderType.DEEPSEEK
            )
        )
        assertEquals(
            "https://api.deepseek.com/v1/tools/asr",
            UrlNormalizer.resolveDeepSeekAsrUrl("https://api.deepseek.com/v1/")
        )
        assertEquals(
            "wss://api.deepseek.com/v1/tools/tts?voice_id=tide&format=pcm&filter_markdown=true",
            UrlNormalizer.resolveDeepSeekTtsWsUrl("https://api.deepseek.com/v1", voiceId = "tide")
        )
        assertEquals(
            "ws://127.0.0.1:8080/v1/tools/tts?voice_id=stella&format=pcm&filter_markdown=true",
            UrlNormalizer.resolveDeepSeekTtsWsUrl("127.0.0.1:8080", voiceId = "stella")
        )
    }

    @Test
    fun polymorphicJson_usesUnderscoreTypeDiscriminatorWithoutCollidingWithTypeProperty() {
        val original = CapabilityRoutingConfig(
            chat = CapabilityBinding.Cloud("conn_1", "deepseek-chat", type = "chat_cloud"),
            asr = CapabilityBinding.Cloud("conn_1", null, type = "asr_cloud"),
            tts = CapabilityBinding.LocalPack("pack_kokoro", type = "tts_local"),
            pronunciation = CapabilityBinding.Disabled("awaiting_download", type = "off")
        )

        val encoded = EloiseJson.instance.encodeToString(CapabilityRoutingConfig.serializer(), original)
        assertTrue("Expected _type discriminator in JSON: $encoded", encoded.contains("\"_type\""))
        assertTrue("Expected literal type field preserved in JSON: $encoded", encoded.contains("\"type\":\"chat_cloud\""))

        val decoded = EloiseJson.instance.decodeFromString(CapabilityRoutingConfig.serializer(), encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun draftVerifier_probesUnsavedDraftAcrossChatAsrAndTts() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization")
                if (auth != "Bearer sk-draft-test-token-123456") {
                    return MockResponse().setResponseCode(401).setBody("""{"error":"bad_token"}""")
                }
                return when (request.path) {
                    "/chat/completions" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"id":"1","choices":[{"message":{"role":"assistant","content":"OK"}}]}""")
                    "/v1/tools/asr" -> {
                        val bodyPreview = request.body.readUtf8()
                        if (!bodyPreview.contains("RIFF")) {
                            MockResponse().setResponseCode(400).setBody("""{"error":"not_wav"}""")
                        } else {
                            MockResponse().setResponseCode(200).setBody("""{"request_id":"req_1","text":"","duration_ms":250}""")
                        }
                    }
                    "/v1/tools/tts" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(Buffer().write(ByteArray(128) { 0x12 }))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            var fakeNs = 1_000_000_000L
            val fakeClock = MonotonicClock {
                fakeNs += 25_000_000L // +25ms each call
                fakeNs
            }
            val verifier = ProviderDraftVerifier(OkHttpClient(), fakeClock)
            val draft = ProviderConnectionDraft(
                providerType = ProviderType.DEEPSEEK,
                rawBaseUrl = server.url("/").toString(),
                rawApiKey = "  sk-draft-test-token-123456  ",
                chatModel = "deepseek-chat",
                voiceId = "stella"
            )

            val report = verifier.verifyAll(draft)
            assertTrue("Expected Chat pass: ${report.chat}", report.chat.passed)
            assertTrue("Expected ASR pass: ${report.asr}", report.asr.passed)
            assertTrue("Expected TTS pass: ${report.tts}", report.tts.passed)
            assertTrue(report.allPassed)
            assertEquals(25L, report.chat.latencyMs)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun modelPackManager_supportsHttpRangeResumeAndRejectsTamperedSha256() = runTest {
        val fullPayload = ByteArray(4096) { idx -> (idx % 251).toByte() }
        val validSha = Hashing.sha256Hex(fullPayload)
        var rangeHeaderSeen: String? = null

        val server = MockWebServer()
        var requestCount = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount++
                return when (request.path) {
                    "/model.onnx" -> {
                        val range = request.getHeader("Range")
                        if (range == null) {
                            // First attempt fails/truncates or let's simulate pre-populated partial file
                            MockResponse().setResponseCode(500)
                        } else {
                            rangeHeaderSeen = range
                            val offset = range.removePrefix("bytes=").removeSuffix("-").toInt()
                            val slice = fullPayload.copyOfRange(offset, fullPayload.size)
                            MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Range", "bytes $offset-${fullPayload.size - 1}/${fullPayload.size}")
                                .setBody(Buffer().write(slice))
                        }
                    }
                    "/corrupt.onnx" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(Buffer().write(ByteArray(128) { 0x7F }))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val tempRoot = Files.createTempDirectory("eloise_packs_test").toFile()
        try {
            val spec = ModelPackSpec(
                id = "test_pack",
                title = "Test Pack",
                summary = "Unit test pack",
                estimatedSizeMb = 1,
                version = "1.0.0",
                artifacts = listOf(
                    ModelPackArtifact(
                        relativeFileName = "weights/model.onnx",
                        downloadUrl = server.url("/model.onnx").toString(),
                        expectedSha256Hex = validSha,
                        expectedSizeBytes = fullPayload.size.toLong()
                    )
                )
            )
            // Seed first 1500 bytes in staging .part file to simulate interrupted prior download
            val partFile = java.io.File(tempRoot, ".staging/test_pack_1.0.0/weights/model.onnx.part")
            partFile.parentFile!!.mkdirs()
            partFile.writeBytes(fullPayload.copyOfRange(0, 1500))

            val manager = ModelPackManager(tempRoot, OkHttpClient())
            val res = manager.downloadAndInstall(spec)
            assertTrue("Expected resumable download to succeed: $res", res.isSuccess)
            assertEquals("bytes=1500-", rangeHeaderSeen)
            assertTrue(manager.isPackReady("test_pack"))

            val installedBytes = java.io.File(res.getOrThrow(), "weights/model.onnx").readBytes()
            assertArrayEquals(fullPayload, installedBytes)

            // Verify tampered SHA-256 is rejected and never promoted to Ready
            val badSpec = spec.copy(
                id = "bad_pack",
                artifacts = listOf(
                    ModelPackArtifact(
                        relativeFileName = "corrupt.onnx",
                        downloadUrl = server.url("/corrupt.onnx").toString(),
                        expectedSha256Hex = validSha,
                        expectedSizeBytes = 128L
                    )
                )
            )
            val badRes = manager.downloadAndInstall(badSpec)
            assertFalse(badRes.isSuccess)
            assertTrue(manager.states.value["bad_pack"] is ModelPackState.Failed)
            assertFalse(manager.isPackReady("bad_pack"))
        } finally {
            server.shutdown()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun backupManager_verifiesIntegrityBlocksSecretLeaksAndRollsBackOnFailure() = runTest {
        val initialWord = VocabularyWordEntity(
            wordLower = "couch",
            displayWord = "couch",
            partOfSpeech = "n.",
            chineseMeaning = "长沙发",
            highestEvidence = WordEvidenceLevel.GUIDED_USED,
            updatedAtEpochMs = 100L
        )

        var currentPayload = LearningBackupPayload(words = listOf(initialWord))
        var failOnNextWrite = false

        val fakeTransactionalStore = object : TransactionalLearningStore {
            override suspend fun readPayload(): LearningBackupPayload = currentPayload
            override suspend fun replaceAllAtomically(payload: LearningBackupPayload) {
                val snapshotBefore = currentPayload
                try {
                    currentPayload = LearningBackupPayload() // simulate clear inside transaction
                    if (failOnNextWrite) {
                        throw IllegalStateException("Simulated SQLite disk full mid-transaction")
                    }
                    currentPayload = payload
                } catch (t: Throwable) {
                    currentPayload = snapshotBefore // transaction rollback
                    throw t
                }
            }
        }

        val backupManager = BackupManager(fakeTransactionalStore) { 1_700_000_000_000L }
        val exportedJson = backupManager.exportBackupJson()

        // 1. Tampered backup payload must fail SHA-256 BEFORE touching store
        val tamperedJson = exportedJson.replace("长沙发", "被篡改释义")
        val tamperedResult = backupManager.validateAndRestore(tamperedJson)
        assertTrue(tamperedResult.isFailure)
        assertEquals("长沙发", currentPayload.words.single().chineseMeaning)

        // 2. Simulated mid-transaction crash preserves original data
        val newWord = initialWord.copy(wordLower = "popcorn", displayWord = "popcorn", chineseMeaning = "爆米花")
        currentPayload = LearningBackupPayload(words = listOf(newWord))
        val validNewBackup = backupManager.exportBackupJson()

        currentPayload = LearningBackupPayload(words = listOf(initialWord))
        failOnNextWrite = true
        val failedRestore = backupManager.validateAndRestore(validNewBackup)
        assertTrue(failedRestore.isFailure)
        assertEquals("couch", currentPayload.words.single().wordLower)

        // 3. Clean restore succeeds atomically
        failOnNextWrite = false
        val cleanRestore = backupManager.validateAndRestore(validNewBackup)
        assertTrue(cleanRestore.isSuccess)
        assertEquals("popcorn", currentPayload.words.single().wordLower)

        // 4. Secret leak guard blocks accidental sk- token in learning notes
        currentPayload = LearningBackupPayload(
            words = listOf(initialWord.copy(chineseMeaning = "sk-abcdefghijklmnopqrstuvwxyz123456"))
        )
        val secretLeakAttempt = runCatching { backupManager.exportBackupJson() }
        assertTrue(secretLeakAttempt.isFailure)
    }

    @Test
    fun pcmFrameAssembler_stitchesOddByteWebSocketFramesAndClampsOverflow() {
        val originalSamples = shortArrayOf(0, 1200, -1200, 20000, -25000, 32767, -32768)
        val rawBytes = ByteBuffer.allocate(originalSamples.size * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply { originalSamples.forEach { putShort(it) } }
            .array()

        // Split 14 bytes into adversarial odd-sized frames: 1, 3, 1, 4, 2, 3
        val slices = listOf(
            rawBytes.copyOfRange(0, 1),
            rawBytes.copyOfRange(1, 4),
            rawBytes.copyOfRange(4, 5),
            rawBytes.copyOfRange(5, 9),
            rawBytes.copyOfRange(9, 11),
            rawBytes.copyOfRange(11, 14)
        )

        val assembler = PcmFrameAssembler(gainMultiplier = 1.0f)
        val reconstructed = java.io.ByteArrayOutputStream()
        for (slice in slices) {
            val alignedOut = assembler.pushChunk(slice)
            assertEquals("Every emitted chunk must be 2-byte aligned", 0, alignedOut.size % 2)
            reconstructed.write(alignedOut)
        }
        assertArrayEquals(rawBytes, reconstructed.toByteArray())

        // Verify gain clamping saturates at Short.MAX_VALUE / MIN_VALUE instead of wrapping sign!
        val loudAssembler = PcmFrameAssembler(gainMultiplier = 2.0f)
        val clampedBytes = loudAssembler.pushChunk(rawBytes)
        val shortBuf = ByteBuffer.wrap(clampedBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val clampedSamples = ShortArray(originalSamples.size) { shortBuf.get(it) }
        assertEquals(2400.toShort(), clampedSamples[1])
        assertEquals(Short.MAX_VALUE, clampedSamples[3]) // 20000 * 2 -> clamped to 32767
        assertEquals(Short.MIN_VALUE, clampedSamples[4]) // -25000 * 2 -> clamped to -32768
    }

    @Test
    fun turnTelemetry_measuresMonotonicStageLatencies() {
        var nowNs = 500_000_000L
        val clock = MonotonicClock { nowNs }
        val tracker = TurnTelemetryTracker(clock)

        val span = tracker.startTurn(turnId = "turn_01", generationId = 1L)
        span.markAsrStarted()
        nowNs += 320_000_000L // +320ms
        span.markAsrFinished()

        span.markLlmStarted()
        nowNs += 410_000_000L // +410ms
        span.markLlmFirstToken()
        nowNs += 150_000_000L // +150ms (560ms since LLM start)
        span.markFirstSentenceChunkReady()

        span.markTtsStarted()
        nowNs += 180_000_000L
        span.markFirstPcmReady(70,10,60,true,2000)
        nowNs += 100_000_000L // +280ms total
        span.markFirstAudioPlaybackStarted()
        span.markFirstPcmReady(999) // Later chunks must not overwrite the first-stage measurements.

        val snap = tracker.recentTurns.value.first()
        assertEquals(320L, snap.asrLatencyMs)
        assertEquals(410L, snap.llmFirstTokenMs)
        assertEquals(560L, snap.firstSentenceReadyMs)
        assertEquals(280L, snap.ttsFirstAudioFrameMs)
        assertEquals(180L, snap.ttsFirstPcmMs)
        assertEquals(70L, snap.ttsNetworkFirstAudioMs)
        assertEquals(10L,snap.ttsConnectionWaitMs);assertEquals(60L,snap.ttsSubmittedFirstAudioMs)
        assertTrue(snap.ttsPreconnected);assertEquals(2000L,snap.ttsPreconnectionLeadMs)
        assertEquals(1160L, snap.endToEndFirstVoiceMs)
    }
}
