package com.eloise.app.core.provider

import kotlin.math.exp
import kotlin.math.ln

/** CTC Viterbi alignment, followed by the publisher's five GOP features + phone identity. */
object PronunciationMath {
    data class Span(val phoneId: Int, val startFrame: Int, val endFrame: Int, val features: FloatArray)

    fun align(logits: FloatArray, width: Int, frames: Int, phones: IntArray, blank: Int = 0): List<Span> {
        require(width > 2 && frames > 0 && logits.size >= frames * width)
        require(phones.isNotEmpty() && phones.all { it in 0 until width && it != blank })
        val repeats = phones.indices.drop(1).count { phones[it] == phones[it - 1] }
        require(frames >= phones.size + repeats) { "语音过短，无法对齐参考文本" }
        val logp = FloatArray(frames * width)
        repeat(frames) { frame ->
            val offset = frame * width
            var peak = Float.NEGATIVE_INFINITY
            repeat(width) { peak = maxOf(peak, logits[offset + it]) }
            require(peak.isFinite()) { "声学模型输出无效" }
            var sum = 0.0
            repeat(width) { sum += exp((logits[offset + it] - peak).toDouble()) }
            val normalizer = peak + ln(sum)
            repeat(width) { logp[offset + it] = (logits[offset + it] - normalizer).toFloat() }
        }
        val states = phones.size * 2 + 1
        val back = ByteArray(frames * states)
        var previous = FloatArray(states) { Float.NEGATIVE_INFINITY }
        previous[0] = logp[blank]
        previous[1] = logp[phones[0]]
        for (frame in 1 until frames) {
            val next = FloatArray(states) { Float.NEGATIVE_INFINITY }
            repeat(states) { state ->
                var best = previous[state]
                var step = 0
                if (state > 0 && previous[state - 1] > best) { best = previous[state - 1]; step = 1 }
                if (state > 1 && state % 2 == 1 && phones[state / 2] != phones[state / 2 - 1] && previous[state - 2] > best) {
                    best = previous[state - 2]; step = 2
                }
                val id = if (state % 2 == 0) blank else phones[state / 2]
                next[state] = best + logp[frame * width + id]
                back[frame * states + state] = step.toByte()
            }
            previous = next
        }
        var state = if (previous[states - 1] > previous[states - 2]) states - 1 else states - 2
        require(previous[state].isFinite()) { "未能将录音与参考文本对齐" }
        val starts = IntArray(phones.size) { frames }
        val ends = IntArray(phones.size)
        for (frame in frames - 1 downTo 0) {
            if (state % 2 == 1) {
                val phone = state / 2
                starts[phone] = frame
                ends[phone] = maxOf(ends[phone], frame + 1)
            }
            state -= back[frame * states + state]
        }
        return phones.indices.map { index ->
            val phone = phones[index]
            val start = starts[index]
            val end = ends[index]
            require(end > start) { "参考音素未对齐" }
            var target = 0f
            var competitor = 0f
            var minimum = Float.POSITIVE_INFINITY
            for (frame in start until end) {
                val offset = frame * width
                val value = logp[offset + phone]
                target += value
                minimum = minOf(minimum, value)
                var bestOther = Float.NEGATIVE_INFINITY
                repeat(width) { if (it != blank && it != phone) bestOther = maxOf(bestOther, logp[offset + it]) }
                competitor += bestOther
            }
            val count = end - start
            val features = FloatArray(5 + width)
            features[0] = (target - competitor) / count
            features[1] = target / count
            features[2] = competitor / count
            features[3] = minimum
            features[4] = count.toFloat()
            features[5 + phone] = 1f
            Span(phone, start, end, features)
        }
    }
}
