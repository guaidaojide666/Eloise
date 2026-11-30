package com.eloise.app.core.learning

import kotlin.math.*

/** FSRS-5 default model, 90% retention, no fuzz. Again uses a one-minute relearning step. */
object Fsrs5 {
    const val DAY_MS = 86_400_000L
    private val w = doubleArrayOf(.40255,1.18385,3.173,15.69105,7.1949,.5345,1.4604,.0046,1.54575,
        .1192,1.01925,1.9395,.11,.29605,2.2698,.2315,2.9898,.51655,.6621)
    data class Schedule(val stability: Double, val difficulty: Double, val dueAt: Long)
    fun schedule(stability: Double, difficulty: Double, lastReview: Long?, now: Long, rating: Int): Schedule {
        require(rating in 1..4 && stability.isFinite() && stability >= 0 && difficulty.isFinite())
        val elapsed = if (lastReview == null) 0.0 else max(0L, now - lastReview).toDouble() / DAY_MS
        val days = floor(elapsed)
        val s: Double
        val d: Double
        fun initialDifficulty(g: Int) = (w[4] - exp((g-1)*w[5]) + 1).coerceIn(1.0,10.0)
        if (stability == 0.0 || lastReview == null) {
            s = w[rating-1]
            d = initialDifficulty(rating)
        } else {
            require(stability in .01..36500.0 && difficulty in 1.0..10.0)
            val r = (1 + (19.0/81) * days / stability).pow(-.5)
            s = when {
                days == 0.0 -> stability * exp(w[17] * (rating - 3 + w[18]))
                rating == 1 -> min(stability / exp(w[17] * w[18]),
                    w[11]*difficulty.pow(-w[12])*((stability+1).pow(w[13])-1)*exp((1-r)*w[14]))
                else -> stability * (1 + exp(w[8]) * (11-difficulty) * stability.pow(-w[9]) *
                    (exp((1-r)*w[10])-1) * (if(rating==2) w[15] else 1.0) * (if(rating==4) w[16] else 1.0))
            }.coerceIn(.01,36500.0)
            d = (w[7]*initialDifficulty(4) + (1-w[7]) *
                (difficulty - w[6]*(rating-3)*(10-difficulty)/9)).coerceIn(1.0,10.0)
        }
        val interval = max(1L, s.roundToLong()).coerceAtMost(36500L)
        return Schedule(s,d,now + if(rating==1) 60_000L else interval*DAY_MS)
    }
}
