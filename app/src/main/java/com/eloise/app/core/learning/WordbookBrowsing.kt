package com.eloise.app.core.learning

import com.eloise.app.core.storage.VocabularyWordEntity

enum class BookWordFilter(val label:String) { ALL("全部"), NEW("未加入"), STUDYING("学习中"), FAVORITE("收藏") }
enum class BookWordOrder(val label:String) { AZ("字母正序"), ZA("字母倒序"), FAVORITED("收藏时间") }

/** Browsing never truncates the book or changes learning evidence. Compose virtualizes visible rows. */
object WordbookBrowsing {
    fun filter(entries:List<BookWord>,learning:Set<String>,favorites:Set<String>,query:String="",
        filter:BookWordFilter=BookWordFilter.ALL,order:BookWordOrder=BookWordOrder.AZ,favoriteTimes:Map<String,Long> = emptyMap()):List<BookWord> {
        val search=query.trim()
        val selected=entries.filter{entry->
            (search.isEmpty() || entry.word.contains(search,true) || entry.meaning.contains(search,true)) &&
                when(filter){BookWordFilter.ALL->true;BookWordFilter.NEW->entry.word !in learning
                    BookWordFilter.STUDYING->entry.word in learning;BookWordFilter.FAVORITE->entry.word in favorites}
        }.sortedBy{it.word}
        return when(order){BookWordOrder.ZA->selected.asReversed();BookWordOrder.FAVORITED->selected.sortedWith(compareByDescending<BookWord>{favoriteTimes[it.word] ?: Long.MIN_VALUE}.thenBy{it.word});else->selected}
    }
    fun favoriteDate(word:String,times:Map<String,Long>,zone:java.time.ZoneId=java.time.ZoneId.systemDefault()):String =
        times[word]?.let{java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString()} ?: "日期未知"
    fun newTargets(entries:List<BookWord>,learning:List<VocabularyWordEntity>,count:Int):List<BookWord> {
        require(count in listOf(5,10,20,50))
        val existing=learning.map{it.wordLower}.toSet()
        return entries.distinctBy{it.word}.filter{it.word !in existing}.take(count)
    }
    fun letterIndex(entries:List<BookWord>,letter:Char):Int = entries.indexOfFirst{it.word.startsWith(letter,true)}
}
