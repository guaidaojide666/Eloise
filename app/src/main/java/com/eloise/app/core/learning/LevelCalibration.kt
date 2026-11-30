package com.eloise.app.core.learning

enum class EnglishBackground(val label:String,val detail:String,val startingLevel:Int) {
    NEW("几乎没学过","从短句和基本需求开始",1),
    PRIMARY("小学英语为主","认识常用词，需要更多开口机会",1),
    MIDDLE("初中英语为主","能看懂熟悉的日常句子",2),
    HIGH("高中英语为主","能理解短文，想把英语用起来",3),
    REGULAR("大学或工作中常用","能说明观点、比较不同选择",4),
    FLUENT("经常讨论复杂话题","想练更细腻、自然的表达",5)
}

data class CalibrationSample(val level:Int,val english:String,val chinese:String,val focus:String)

object CalibrationSamples {
    const val SOURCE="https://github.com/standardebooks/lewis-carroll_alices-adventures-in-wonderland/blob/8da5cac1a4ec2c811322eff79daa5e11e851a813/src/epub/text/chapter-1.xhtml"
    const val CEFR="https://www.coe.int/en/web/common-european-framework-reference-languages/table-1-cefr-3.3-common-reference-levels-global-scale"
    val entries=listOf(
        CalibrationSample(1,"I shall be late!","我要迟到了！","能理解简短的日常意思"),
        CalibrationSample(2,"So she set to work, and very soon finished off the cake.","于是她开始吃，很快就把蛋糕吃完了。","能跟上熟悉的动作和结果"),
        CalibrationSample(3,"In another moment down went Alice after it, never once considering how in the world she was to get out again.","转眼间，爱丽丝也跟着跳了下去，完全没想过自己究竟要怎么再出来。","能连贯理解动作与补充说明"),
        CalibrationSample(4,"Either the well was very deep, or she fell very slowly, for she had plenty of time as she went down to look about her and to wonder what was going to happen next.","不是井特别深，就是她下落得特别慢；因为往下掉时，她有充足的时间环顾四周，琢磨接下来会发生什么。","能梳理较长句子中的因果关系"),
        CalibrationSample(5,"So she was considering in her own mind (as well as she could, for the hot day made her feel very sleepy and stupid), whether the pleasure of making a daisy-chain would be worth the trouble of getting up and picking the daisies, when suddenly a White Rabbit with pink eyes ran close by her.","她正尽力琢磨着：天气炎热，人又困又迷糊，起身去摘雏菊、编花环的乐趣，值不值得费这番功夫？这时，一只粉红眼睛的白兔忽然从她身旁跑过。","能处理插入说明、取舍和叙事转折"),
        CalibrationSample(6,"She generally gave herself very good advice, (though she very seldom followed it), and sometimes she scolded herself so severely as to bring tears into her eyes; and once she remembered trying to box her own ears for having cheated herself in a game of croquet she was playing against herself, for this curious child was very fond of pretending to be two people.","她通常很会给自己提好建议，却很少照着做；有时还会把自己训哭。她记得，有一回自己一人扮两人打槌球，作弊后竟想扇自己的耳光——这个古灵精怪的孩子，就喜欢假装自己是两个人。","能理解较长结构、叙述语气与自我反讽")
    )
    fun at(level:Int)=entries.single{it.level==level}
}

data class CalibrationProposal(val level:Int,val ready:Boolean,val crossed:Boolean,val explanation:String)

/** Comfort is a user report (0 unread, 1 hard, 2 manageable, 3 easy), never an exam score. */
data class CalibrationDraft(val background:Int=-1,val activeLevel:Int=2,val step:Int=0,
    val overrideLevel:Int=0,val ratings:List<Int> = List(6){0},val translationMask:Int=0) {
    init {
        require(background in -1..EnglishBackground.entries.lastIndex && activeLevel in 1..6 && step in 0..2 && overrideLevel in 0..6)
        require(ratings.size==6 && ratings.all{it in 0..3} && translationMask in 0..63)
        require(step==0 || background>=0)
        require(step!=2 || (0..4).any{ratings[it]>0 && ratings[it+1]>0})
    }
    fun rate(level:Int,comfort:Int):CalibrationDraft {
        require(level in 1..6 && comfort in 1..3)
        return copy(ratings=ratings.mapIndexed{i,value->if(i==level-1)comfort else value},overrideLevel=0)
    }
    fun reveal(level:Int):CalibrationDraft {require(level in 1..6);return copy(translationMask=translationMask or (1 shl(level-1)))}
    fun translated(level:Int):Boolean {require(level in 1..6);return translationMask and(1 shl(level-1))!=0}
    fun proposal():CalibrationProposal {
        val ready=(0..4).any{ratings[it]>0 && ratings[it+1]>0}
        val supported=(1..6).filter{ratings[it-1]>=2}
        val crossed=(1..6).any{low->ratings[low-1]==1 && supported.any{it>low}}
        val anchor=EnglishBackground.entries.getOrNull(background)?.startingLevel ?: activeLevel
        val level=when {
            crossed->anchor
            supported.isNotEmpty()->supported.max()
            else->((1..6).firstOrNull{ratings[it-1]>0}?.minus(1) ?: anchor).coerceIn(1,6)
        }
        return CalibrationProposal(level,ready,crossed,when {
            !ready->"请至少比较两个相邻档位，再查看建议。"
            crossed->"几档体感存在交叉差异，先用背景选择作起点；你可以多看一档或自行调整。"
            supported.isEmpty()->"看过的例句都偏难，可以先从更轻的一档练起。"
            else->"建议从你已看过、能跟上的较高一档开始练习。"
        })
    }
    fun selectedLevel():Int {check(background>=0 && proposal().ready);return overrideLevel.takeIf{it>0} ?: proposal().level}
    fun nextComparison():Int {
        val preferred=if(ratings[activeLevel-1]==3)activeLevel+1 else activeLevel-1
        return preferred.takeIf{it in 1..6 && ratings[it-1]==0}
            ?: (1..6).filter{ratings[it-1]==0}.minByOrNull{kotlin.math.abs(it-activeLevel)} ?: activeLevel
    }
    fun saved()=listOf(1,background,activeLevel,step,overrideLevel)+ratings+translationMask
    companion object {
        fun restore(values:List<Int>):CalibrationDraft?=runCatching {
            require(values.size==12 && values[0]==1)
            CalibrationDraft(values[1],values[2],values[3],values[4],values.subList(5,11).toList(),values[11])
        }.getOrNull()
    }
}
