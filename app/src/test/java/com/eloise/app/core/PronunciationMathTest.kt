package com.eloise.app.core

import com.eloise.app.core.provider.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PronunciationMathTest {
    @Test fun matchesTorchaudioAlignmentOnRealLearnerLogits() {
        val fixtureText = requireNotNull(javaClass.getResourceAsStream("/pronunciation-fixture.json"))
            .bufferedReader().use { it.readText() }
        val fixture = Json.parseToJsonElement(fixtureText).jsonObject
        val config = Json.parseToJsonElement(File("src/main/assets/pronunciation/config.json").readText()).jsonObject
        val vocab = config.getValue("vocab").jsonArray.map { it.jsonPrimitive.content }
        val ids = fixture.getValue("phones").jsonArray.map { vocab.indexOf(it.jsonPrimitive.content) }.toIntArray()
        val bytes = requireNotNull(javaClass.getResourceAsStream("/pronunciation-logits.bin")).use { it.readBytes() }
        val buffer = ByteBuffer.wrap(bytes)
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val logits = FloatArray(buffer.remaining()).also { buffer.get(it) }
        val spans = PronunciationMath.align(logits, config.getValue("output_dim").jsonPrimitive.int, 168, ids)
        val regressor = PronunciationRegressor.parse(File("src/main/assets/pronunciation/regressor.json").readText())
        spans.forEachIndexed { i, span ->
            assertEquals("phone $i start", fixture.getValue("starts").jsonArray[i].jsonPrimitive.int, span.startFrame * 20)
            assertEquals("phone $i end", fixture.getValue("ends").jsonArray[i].jsonPrimitive.int, span.endFrame * 20)
            assertEquals("phone $i regression", fixture.getValue("scores").jsonArray[i].jsonPrimitive.int.toDouble(),
                regressor.predict(span.features) * 50, 1.0)
        }
    }
    @Test fun repeatedPhonesRequireABlankBetweenOccurrences() {
        val logits = floatArrayOf(0f, 6f, -2f, 6f, 0f, -2f, 0f, 6f, -2f)
        val spans = PronunciationMath.align(logits, 3, 3, intArrayOf(1, 1))
        assertEquals(listOf(0, 2), spans.map { it.startFrame })
        assertEquals(listOf(1, 3), spans.map { it.endFrame })
        assertEquals(1f, spans[0].features[6])
    }

    @Test fun gopMeasuresTargetAgainstCompetingPhoneRatherThanBlank() {
        val good = PronunciationMath.align(floatArrayOf(10f, 3f, 0f), 3, 1, intArrayOf(1)).single()
        val bad = PronunciationMath.align(floatArrayOf(10f, 0f, 3f), 3, 1, intArrayOf(1)).single()
        assertEquals(3f, good.features[0], .00001f)
        assertEquals(-3f, bad.features[0], .00001f)
        assertEquals(1f, good.features[4])
        assertEquals(good.features[1], good.features[3], .00001f)
    }

    @Test fun ctcFindsGlobalBestPathRatherThanGreedyPhoneMatches() {
        val spans = PronunciationMath.align(floatArrayOf(
            0f, 8f, -8f, 0f, 6f, 5f, 0f, -8f, 8f
        ), 3, 3, intArrayOf(1, 2))
        assertEquals(0, spans.first().startFrame)
        assertEquals(2, spans.first().endFrame)
        assertEquals(2, spans.last().startFrame)
    }

    @Test fun impossibleAlignmentIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationMath.align(FloatArray(6), 3, 2, intArrayOf(1, 1))
        }
    }

    @Test fun lexiconHandlesContractionsAndRejectsUnknownWordsAndNumbers() {
        val lexicon = PronunciationLexicon(sequenceOf("i'm AY1 M", "here HH IY1 R", "here(2) HH IH1 R"))
        assertEquals(listOf("AY0", "M"), lexicon.words("I'm here!").first().phones)
        assertThrows(IllegalArgumentException::class.java) { lexicon.words("inventedword") }
        assertThrows(IllegalArgumentException::class.java) { lexicon.words("here 42") }
        assertThrows(IllegalArgumentException::class.java) { lexicon.words("你好 here") }
    }

    @Test fun treeEvaluatorUsesTrainedLeafValuesAndClampsOnlyOutputRange() {
        val model = PronunciationRegressor.parse("""{"initial":1.0,"learningRate":0.5,"trees":[{"left":[1,-1,-1],"right":[2,-1,-1],"feature":[0,-2,-2],"threshold":[0.0,-2.0,-2.0],"value":[0.0,-1.0,1.0]}]}""")
        assertEquals(.5, model.predict(floatArrayOf(0f)), .000001)
        assertEquals(1.5, model.predict(floatArrayOf(1f)), .000001)
    }
}
