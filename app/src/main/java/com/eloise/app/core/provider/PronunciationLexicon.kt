package com.eloise.app.core.provider

import java.util.Locale

/** CMUdict reference phones. Unknown words are rejected rather than silently omitted. */
class PronunciationLexicon(lines: Sequence<String>) {
    data class Word(val text: String, val phones: List<String>)
    private val entries: Map<String, List<String>> = buildMap {
        lines.forEach { line ->
            val columns = line.substringBefore("#").trim().split(Regex("\\s+"))
            if (columns.size > 1 && !columns[0].contains("(")) {
                // This released scorer uses SpeechOcean's zero-stress vowel inventory.
                put(columns[0].lowercase(Locale.US), columns.drop(1).map { it.replace(Regex("[12]$"), "0") })
            }
        }
    }

    fun words(text: String): List<Word> {
        require(!Regex("[^\\x00-\\x7F]").containsMatchIn(text.replace('’', '\''))) { "发音评估目前支持英语文本" }
        val tokens = Regex("[a-zA-Z]+(?:['’][a-zA-Z]+)*").findAll(text).map { it.value.replace('’', '\'') }.toList()
        require(tokens.isNotEmpty() && tokens.size <= 60) { "请使用 1–60 个英文单词评估" }
        require(!text.any { it.isDigit() }) { "请将参考文本中的数字写成英文单词后重试" }
        return tokens.map { word -> Word(word, requireNotNull(entries[word.lowercase(Locale.US)]) { "发音词典暂未收录：$word；请修改参考文本" }) }
    }
}
