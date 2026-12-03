package com.eloise.app.core.pipeline

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Keep a short reply in one synthesis request so sentence prosody is not reset at every clause. */
object ConversationalSpeech {
    // Only strong turn-initial cues should suspend vocabulary suggestions. "I mean well"
    // and references to something the speaker said yesterday are ordinary conversation.
    private val repairOpening = Regex(
        """^(?:(?:no\b[\s\p{P}]+)+i (?:mean|meant|said)\b|i meant(?=[\s\p{P}])(?!\s+to\b)|what i meant (?:was|to say)\b|what i was trying to say\b|(?:sorry[\s\p{P}]+)?you misheard me\b|that(?:'|’)s not what i (?:said|meant)\b|不是[\s，,。]*我(?:是说|的意思是)|你听错了)""",
        RegexOption.IGNORE_CASE
    )

    fun opensWithClarification(text: String): Boolean = repairOpening.containsMatchIn(text.trimStart())

    const val CLARIFICATION = """The speaker is revisiting the preceding exchange. Take their latest clarification as the best evidence of what they mean. Earlier transcription and your own previous reply may be wrong.
        If the meaning is clear in casual chat, open with the actual answer. Skip any preamble about what you heard or understood. Leave room for the speaker to take the floor.
        If the meaning is still unclear, ask about only the missing point, or briefly state the uncertainty if questions are disabled. Never diagnose a learner mistake from the disputed transcript.
        In teaching mode, when the clarification itself needs a correction, give one natural version and one short, concrete reason. Name the word, subject, or pattern that makes it work. Saying 'that's more natural' on its own doesn't teach it. Preserve a meaningful distinction such as a positive versus a negative question. Let the learner try it before switching back to the topic."""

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
        For a simple personal question, start with the answer and, if it feels natural, one specific detail the other person could pick up on. Leave room for them to speak. Save the longer story for when they ask. Avoid closing every turn with a question.
        Follow a speaker's restatement even if they use different words from the transcript. Only check the uncertain part if it changes your answer.
        Let the character's background and relationship shape the reaction, without reciting facts about the character.
        Keep the requested English level without adopting teacher-like language. Do not force filler words, laughter, exaggerated emotion or stage directions.
        If a voice transcript is ambiguous or implausible, ask one brief clarification instead of confidently inventing the intended words.
        Respect all conversation preferences, including no-question preference; when questions are disabled, state the uncertainty briefly."""
}
