package com.eloise.app.core.audio

import android.media.audiofx.NoiseSuppressor

/** Device-dependent preprocessor. It is not a target-speaker recognizer. */
internal object CaptureNoiseReduction {
    fun attach(sessionId:Int,enabled:Boolean):NoiseSuppressor? {
        val effect=try{if(NoiseSuppressor.isAvailable())NoiseSuppressor.create(sessionId)else null}catch(_:Exception){null}
        if(effect!=null)try{effect.enabled=enabled}catch(_:Exception){runCatching{effect.release()};return null}
        return effect
    }
}
