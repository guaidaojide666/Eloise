package com.eloise.app.core.pipeline

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/** Network/reply waits are bounded; time spent explicitly editing an unsent draft is not. */
internal suspend fun awaitVoiceReply(state:StateFlow<LiveSessionUiState>,messageCount:Int,discardRevision:Long,
    onConfirmation:()->Unit):Boolean {
    var result=withTimeout(120000){state.first{it.pendingVoice!=null || it.bubbles.size>messageCount || it.errorBanner!=null || it.discardedRecordingRevision>discardRevision}}
    while(true){
        if(result.pendingVoice!=null){onConfirmation();result=state.first{it.pendingVoice==null};continue}
        if(result.discardedRecordingRevision>discardRevision)return false
        if(result.activeStatusText==null){check(result.errorBanner==null){result.errorBanner.orEmpty()};return true}
        result=withTimeout(120000){state.first{it.pendingVoice!=null || it.activeStatusText==null || it.discardedRecordingRevision>discardRevision}}
    }
}
