package com.eloise.app.core

import com.eloise.app.core.provider.EdgeMp3Frames
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EdgeMp3FramesTest {
    private fun frame(padding:Boolean=false)=byteArrayOf(255.toByte(),243.toByte(),if(padding)102 else 100,196.toByte())+ByteArray(if(padding)141 else 140)
    private fun fixture()=listOf(File("src/androidTest/assets/edge-stream-fixture.mp3"),File("app/src/androidTest/assets/edge-stream-fixture.mp3")).first{it.isFile}.readBytes()
    @Test fun realMp3SurvivesOneByteNetworkFragmentationWithoutChangingAnyFrame() {
        val input=fixture();val parser=EdgeMp3Frames();val frames=input.flatMap{parser.append(byteArrayOf(it))};parser.finish()
        assertEquals(490,frames.size);assertTrue(frames.all{it.size==144})
        assertArrayEquals(input,frames.fold(byteArrayOf()){a,b->a+b})
    }
    @Test fun coalescedPacketsAndFramePaddingPreserveBoundaries() {
        val expected=listOf(frame(),frame(true),frame());val parser=EdgeMp3Frames()
        val actual=parser.append(expected.fold(byteArrayOf()){a,b->a+b});parser.finish()
        assertEquals(expected.size,actual.size);expected.zip(actual).forEach{assertArrayEquals(it.first,it.second)}
    }
    @Test fun splitId3IsSkippedWithoutPassingMetadataToTheCodec() {
        val header=byteArrayOf(73,68,51,4,0,0,0,0,0,5)+ByteArray(5)
        val parser=EdgeMp3Frames();val out=(header+frame()).flatMap{parser.append(byteArrayOf(it))};parser.finish()
        assertEquals(1,out.size);assertArrayEquals(frame(),out.single())
    }
    @Test fun truncatedFrameAndEmptyOrMetadataOnlyAudioAreRejected() {
        for(bytes in listOf(byteArrayOf(),frame().dropLast(1).toByteArray(),byteArrayOf(73,68,51,4,0,0,0,0,0,0))) {
            assertTrue(runCatching{val parser=EdgeMp3Frames();parser.append(bytes);parser.finish()}.isFailure)
        }
    }
    @Test fun unsupportedVersionRateStereoFreeFormatAndGarbageFailClosed() {
        val invalid=listOf(frame().also{it[1]=251.toByte()},frame().also{it[2]=96},frame().also{it[3]=0},frame().also{it[2]=4},byteArrayOf(1,2,3,4))
        invalid.forEach{assertTrue(runCatching{EdgeMp3Frames().append(it)}.isFailure)}
    }
    @Test fun oversizedId3AndNetworkPacketsAreRejectedBeforeGrowingBuffers() {
        assertTrue(runCatching{EdgeMp3Frames().append(byteArrayOf(73,68,51,4,0,0,0,4,0,0))}.isFailure)
        assertTrue(runCatching{EdgeMp3Frames().append(ByteArray(256*1024+1))}.isFailure)
    }
}
