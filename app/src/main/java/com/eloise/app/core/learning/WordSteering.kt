package com.eloise.app.core.learning

import java.util.Locale
import kotlin.random.Random

data class SteeringRequest(val sessionId:String,val turnId:String,val recentUserText:List<String>,
    val assistantText:Map<String,String>,val isCurrent:()->Boolean)
data class SteeringTurn(val sessionId:String="",val turnId:String="",val index:Int=0,
    val eligible:Boolean=false,val guidedCues:Map<String,String> = emptyMap(),val isCurrent:()->Boolean={false})
data class SteeringHint(val word:String?=null,val instructions:String="")

/** Optional suggestions use the current reply request; there is no extra model call or automatic review. */
class WordSteeringEngine(private val dueWords:suspend()->List<String>,private val enabled:()->Boolean,
    private val random:()->Double={Random.nextDouble()}) {
    private data class Attempt(val word:String,val index:Int)
    private var session:String?=null
    private var index=0
    private var lastAttempt:Int?=null
    private var lastWord:String?=null
    private val attemptedWords=mutableSetOf<String>()
    private val attempts=linkedMapOf<String,Attempt>()

    @Synchronized fun reset(sessionId:String) {
        session=sessionId;index=0;lastAttempt=null;lastWord=null;attempts.clear();attemptedWords.clear()
    }
    @Synchronized fun open(request:SteeringRequest):SteeringTurn {
        if(!request.isCurrent())return SteeringTurn()
        if(session!=request.sessionId)reset(request.sessionId)
        index++
        attempts.entries.removeAll{index-it.value.index>COOLDOWN_TURNS}
        val cues=attempts.mapNotNull{(id,attempt)->
            request.assistantText[id]?.takeIf{it.isNotBlank()}?.let{attempt.word to it}
        }.toMap()
        val eligible=enabled() && (lastAttempt==null || index-checkNotNull(lastAttempt)>COOLDOWN_TURNS) &&
            !sensitive(request.recentUserText.takeLast(3).joinToString("\n")) && random()<PROBABILITY
        return SteeringTurn(request.sessionId,request.turnId,index,eligible,cues,request.isCurrent)
    }
    suspend fun prepare(turn:SteeringTurn):SteeringHint {
        if(!turn.eligible || !turn.isCurrent())return SteeringHint()
        val words=dueWords().filter{it.length in 1..40 && EnglishLemmatizer.WORD.matches(it)}.distinct()
        return synchronized(this) {
            if(session!=turn.sessionId || index!=turn.index || !turn.isCurrent())return@synchronized SteeringHint()
            if(words.isEmpty())return@synchronized SteeringHint()
            if(words.all{it in attemptedWords})attemptedWords.clear()
            val word=words.firstOrNull{it !in attemptedWords && it!=lastWord} ?: words.first{it !in attemptedWords}
            lastAttempt=index;lastWord=word
            attemptedWords+=word
            attempts["${turn.turnId}_ai"]=Attempt(word,index)
            SteeringHint(word,"""Optional spaced-vocabulary suggestion: "$word".
                Use this word once in your own reply ONLY if it fits the current topic naturally.
                If it does not fit, omit it. Never change the topic just to include it, quiz the learner, ask them to repeat it, or announce a vocabulary exercise.
                Ignore this suggestion when the user seems distressed, grieving, ill, or needs emotional support, even if keyword checks missed it.
                Keep the conversation natural; communication preferences, no-question rules and the user's current intent take priority.
            """.trimIndent())
        }
    }
    companion object {
        const val PROBABILITY=.20
        const val COOLDOWN_TURNS=3
        private val emotionalEnglish=Regex("\\b(sad|grief|grieving|funeral|died|death|depressed|depression|suicid\\w*|self[- ]?harm|hopeless|anxious|anxiety|panic|scared|afraid|lonely|trauma|hospital|pain|illness|cancer|divorce|breakup)\\b|lost my (job|mother|father|friend|partner)|please just listen|don['’]t change the (subject|topic)")
        private val emotionalChinese=Regex("难过|伤心|去世|离世|葬礼|抑郁|焦虑|恐慌|害怕|孤独|绝望|生病|住院|疼痛|癌症|分手|离婚|自杀|自残|失业|压力很大|情绪低落|不要转移话题|只想倾诉")
        fun sensitive(text:String):Boolean=emotionalEnglish.containsMatchIn(text.lowercase(Locale.ROOT)) || emotionalChinese.containsMatchIn(text)
    }
}
