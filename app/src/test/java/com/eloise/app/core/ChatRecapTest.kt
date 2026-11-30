package com.eloise.app.core

import com.eloise.app.core.learning.ChatRecap
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.ChatRole
import org.junit.Assert.*
import org.junit.Test

class ChatRecapTest {
    @Test fun excludesEmptySystemStreamingAndInterruptedRepliesWithoutInventingUserTurns() {
        val user=ConversationBubble("u",ChatRole.USER,"I tried a new recipe.",assistedRead=true)
        val data=listOf(user,ConversationBubble("a",ChatRole.ASSISTANT,"How did it go?"),
            ConversationBubble("partial",ChatRole.ASSISTANT,"unfinished",replyInterrupted=true),
            ConversationBubble("stream",ChatRole.USER,"still changing",isStreaming=true),
            ConversationBubble("s",ChatRole.SYSTEM,"private instruction"),ConversationBubble("empty",ChatRole.USER,"  "))
        val recap=ChatRecap.capture(data)
        assertEquals(1,recap.userTurns);assertEquals(1,recap.assistantReplies);assertEquals(listOf(user),recap.recent)
        assertTrue(recap.recent.single().assistedRead)
    }
    @Test fun capsRecentExamplesInOriginalOrderWhileCountingWholeSessionAndSupportsEmpty() {
        val data=(1..30).map{ConversationBubble("u$it",ChatRole.USER,"Example $it")}
        val recap=ChatRecap.capture(data)
        assertEquals(30,recap.userTurns);assertEquals((19..30).map{"u$it"},recap.recent.map{it.id})
        assertEquals(ChatRecap(0,0,emptyList()),ChatRecap.capture(emptyList()))
    }
}
