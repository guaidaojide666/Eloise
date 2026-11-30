package com.eloise.app.core

import com.eloise.app.core.learning.*
import org.junit.Assert.*
import org.junit.Test

class LevelCalibrationTest {
    @Test fun backgroundOnlySelectsAStartingSampleAndCannotApplyAnUnratedLevel() {
        EnglishBackground.entries.forEachIndexed{i,background->
            val draft=CalibrationDraft(background=i,activeLevel=background.startingLevel)
            assertFalse(draft.proposal().ready)
            assertThrows(IllegalStateException::class.java){draft.selectedLevel()}
        }
    }
    @Test fun adjacentComparisonsAreRequiredAndSuggestionsDoNotPromoteBeyondSupportedSamples() {
        val draft=CalibrationDraft(background=2).rate(2,3).rate(4,2)
        assertFalse(draft.proposal().ready)
        val compared=draft.rate(3,2)
        assertTrue(compared.proposal().ready);assertEquals(4,compared.proposal().level)
        assertEquals(4,CalibrationDraft(background=3).rate(3,3).rate(4,3).proposal().level)
    }
    @Test fun allHardSamplesSuggestALowerStartingPointWithinBounds() {
        assertEquals(1,CalibrationDraft(background=0).rate(1,1).rate(2,1).proposal().level)
        assertEquals(4,CalibrationDraft(background=5).rate(5,1).rate(6,1).proposal().level)
    }
    @Test fun crossedComfortReportsAreFlaggedAndCanBeManuallyOverridden() {
        val draft=CalibrationDraft(background=2).rate(2,1).rate(3,3)
        assertTrue(draft.proposal().crossed);assertTrue(draft.proposal().explanation.contains("交叉"))
        assertEquals(2,draft.proposal().level)
        assertEquals(4,draft.copy(overrideLevel=4).selectedLevel())
        assertEquals(listOf(0,1,3,0,0,0),draft.ratings)
    }
    @Test fun draftRestoresAcrossRecreationAndRejectsCorruptOrIncompleteState() {
        val draft=CalibrationDraft(background=3,activeLevel=3).rate(3,2).rate(4,1).reveal(3).copy(step=2,overrideLevel=4)
        assertEquals(draft,CalibrationDraft.restore(draft.saved()))
        assertTrue(draft.translated(3));assertFalse(draft.translated(2))
        assertNull(CalibrationDraft.restore(listOf(1,2,3)))
        assertNull(CalibrationDraft.restore(draft.saved().toMutableList().apply{this[0]=2}))
        assertNull(CalibrationDraft.restore(draft.saved().toMutableList().apply{this[6]=9}))
        assertNull(CalibrationDraft.restore(CalibrationDraft().saved().toMutableList().apply{this[3]=2}))
    }
    @Test fun nextComparisonHandlesBothEndsAndNeverSelectsOutsideTheSixLevels() {
        assertEquals(2,CalibrationDraft(background=0,activeLevel=1).rate(1,1).nextComparison())
        assertEquals(5,CalibrationDraft(background=5,activeLevel=6).rate(6,3).nextComparison())
        assertThrows(IllegalArgumentException::class.java){CalibrationDraft().rate(0,1)}
        assertThrows(IllegalArgumentException::class.java){CalibrationDraft().reveal(7)}
    }
    @Test fun everyPracticeLevelHasAnAttributedEnglishSampleAndChineseGuide() {
        assertEquals((1..6).toList(),CalibrationSamples.entries.map{it.level})
        assertTrue(CalibrationSamples.entries.all{it.english.isNotBlank() && it.chinese.isNotBlank() && it.focus.isNotBlank()})
        val lengths=CalibrationSamples.entries.map{Regex("[A-Za-z]+(?:['’-][A-Za-z]+)*").findAll(it.english).count()}
        assertTrue(lengths.zipWithNext().all{(low,high)->low<high})
        assertTrue(CalibrationSamples.SOURCE.contains("8da5cac1a4ec2c811322eff79daa5e11e851a813"))
    }
}
