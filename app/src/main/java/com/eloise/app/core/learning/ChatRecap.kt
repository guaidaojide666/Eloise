package com.eloise.app.core.learning

import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.ChatRole

/** A read-only view of recorded messages, with no inferred mastery or aggregate score. */
data class ChatRecap(val userTurns:Int,val assistantReplies:Int,val recent:List<ConversationBubble>) {
    companion object {
        const val RECENT_LIMIT=12
        fun capture(bubbles:List<ConversationBubble>):ChatRecap {
            val completed=bubbles.filter{it.text.isNotBlank() && !it.isStreaming}
            val user=completed.filter{it.role==ChatRole.USER && it.speechTranscript?.correctionOf==null}
            val revisions=completed.filter{it.role==ChatRole.USER && it.speechTranscript?.correctionOf!=null}.associateBy{it.speechTranscript!!.correctionOf}
            return ChatRecap(user.size,completed.count{it.role==ChatRole.ASSISTANT && !it.replyInterrupted},
                user.takeLast(RECENT_LIMIT).map{revisions[it.id] ?: it})
        }
    }
}
