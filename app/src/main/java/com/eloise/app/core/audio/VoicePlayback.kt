package com.eloise.app.core.audio

import java.io.File

/** Playback boundary shared by the Android player and pipeline regression tests. */
interface VoicePlayback {
    fun startPlaybackLoop(generationId: Long, onFirstAudioFramePlayed: () -> Unit = {})
    fun interruptAsync()
    fun playLocalWavFile(wavFile: File, generationId: Long)
    fun playLocalWavFileObserved(wavFile:File,generationId:Long,stillCurrent:()->Boolean,onFirstFrame:()->Unit) {
        throw UnsupportedOperationException("播放器未提供首帧通知")
    }
    fun playLocalWavFile(wavFile: File, generationId: Long, stillCurrent: () -> Boolean) {
        if(stillCurrent())playLocalWavFile(wavFile,generationId)
    }
}
