package com.eloise.app.core.pipeline

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Keep a short reply in one synthesis request so sentence prosody is not reset at every clause. */
object ConversationalSpeech {
    fun phrases(chunks:Flow<String>,limit:Int=240):Flow<String> = flow {
        require(limit>=40)
        val pending=StringBuilder()
        chunks.collect{chunk->
            val text=chunk.trim()
            if(text.isNotEmpty()) {
                if(pending.isNotEmpty() && pending.length+1+text.length>limit){emit(pending.toString());pending.clear()}
                if(pending.isNotEmpty())pending.append(' ')
                pending.append(text)
                if(pending.length>=limit){emit(pending.toString());pending.clear()}
            }
        }
        if(pending.isNotEmpty())emit(pending.toString())
    }
    const val INSTRUCTIONS="""This is a casual voice conversation with a familiar person, not a listening exercise, interview or lesson narration.
        React directly to what the person says. Avoid routinely paraphrasing their question or opening with stock phrases such as 'Oh, I see' or 'You're asking if'.
        Prefer natural contractions, everyday spoken phrasing and one concrete thought. Usually one or two short sentences; a brief reaction is enough when it fits.
        Let the character's background and relationship shape the reaction, without reciting facts about the character.
        Keep the requested English level without adopting teacher-like language. Do not force filler words, laughter, exaggerated emotion or stage directions.
        If a voice transcript is ambiguous or implausible, ask one brief clarification instead of confidently inventing the intended words.
        Respect all conversation preferences, including no-question preference; when questions are disabled, state the uncertainty briefly."""
}
