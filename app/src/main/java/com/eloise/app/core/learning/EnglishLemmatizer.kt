package com.eloise.app.core.learning

import java.util.Locale

/** WordNet Morphy: exception tables first, dictionary-checked suffix rules, all possible lemmas. */
class EnglishLemmatizer(private val dictionaries: Map<String, Set<String>>,
                        private val exceptions: Map<String, Map<String, List<String>>>) {
    private val rules = mapOf(
        "noun" to listOf("s" to "", "ses" to "s", "xes" to "x", "zes" to "z", "ches" to "ch", "shes" to "sh", "men" to "man", "ies" to "y"),
        "verb" to listOf("s" to "", "ies" to "y", "es" to "e", "es" to "", "ed" to "e", "ed" to "", "ing" to "e", "ing" to ""),
        "adj" to listOf("er" to "", "est" to "", "er" to "e", "est" to "e"))
    fun candidates(raw: String): List<String> {
        val word = raw.trim().lowercase(Locale.US).replace('’','\'')
        if (!WORD.matches(word)) return emptyList()
        return buildSet {
            dictionaries.forEach { (pos, dictionary) ->
                exceptions[pos]?.get(word)?.filter { it in dictionary }?.forEach { add(it) }
                if (word in dictionary) add(word)
                rules[pos].orEmpty().forEach { (suffix, replacement) ->
                    if (word.endsWith(suffix)) {
                        val base = word.dropLast(suffix.length) + replacement
                        if (base in dictionary) add(base)
                    }
                }
            }
        }.toList().ifEmpty { listOf(word) }
    }
    companion object { val WORD = Regex("[a-z]+(?:['-][a-z]+)*") }
}
