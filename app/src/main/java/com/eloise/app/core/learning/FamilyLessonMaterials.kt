package com.eloise.app.core.learning

/** Original conversation practice; the bands describe tasks, not certified word levels. */
internal object FamilyLessonMaterials {
    private fun w(word:String,meaning:String,pos:String,example:String)=LessonWord(word,meaning,pos,example)
    private fun lesson(level:Int,scene:String,ai:String,learner:String,focus:String,goals:List<String>,vararg words:LessonWord)=
        LessonPlan("family_$level","家庭与朋友",scene,ai,learner,goals,words.toList(),level,focus+
            " Use fictional people if the learner prefers; do not assume close or conventional family relationships. Let the learner talk about a friend or skip personal details. Never invent personal facts about the learner.").validated()

    fun plan(level:Int):LessonPlan {
        require(level in 1..6)
        return when(level) {
            1->lesson(level,"Introducing a friend and describing one thing you enjoy doing together",
                "a patient new friend asking one short question at a time","a learner introducing a real or fictional person",
                "Practise 'This is ...', 'We like ...' and short present-tense statements. Accept a name or one-word answer, then model one useful short sentence without turning it into a quiz.",
                listOf("介绍一位亲友或虚构人物","说一句住处或日常情况","说出一项喜欢一起做的事"),
                w("friend","朋友","n.","This is my friend, Sam."),w("family","家人；家庭","n.","My family is small."),
                w("home","家","n.","We are at home."),w("live","居住","v.","I live with a friend."),
                w("like","喜欢","v.","We like music."),w("together","一起","adv.","We cook together."))
            2->lesson(level,"Arranging a relaxed evening at home with a cousin or friend",
                "a friendly visitor discussing a simple evening plan","a host explaining a routine and making a small plan",
                "Practise frequency words, 'Would you like ...?' and simple arrangements with 'can'. Ask about one activity or time at a time; confirm the plan in short everyday sentences.",
                listOf("描述平常如何与亲友相处","邀请对方参加一项简单活动","确认时间和需要准备的东西"),
                w("cousin","堂兄弟姐妹；表兄弟姐妹","n.","My cousin usually comes on Friday."),
                w("visit","看望；拜访","v.","Can you visit us this weekend?"),
                w("snack","小吃；零食","n.","Would you like a snack before the film?"),
                w("calendar","日历；日程表","n.","Let's put the date on the calendar."),
                w("couch","长沙发","n.","We can sit on the couch."),
                w("share","分享；共用","v.","We can share the food."))
            3->lesson(level,"Explaining what you miss about familiar people and keeping in touch while away",
                "a considerate friend helping the learner explain a particular feeling","a learner describing one memory and suggesting a way to stay connected",
                "Practise 'miss + -ing', a specific example with past tense, and reasons with 'because'. Clarify unclear meaning before responding; help express one feeling without assuming its cause or offering therapy.",
                listOf("具体说明想念的是人、活动还是环境","用一段经历解释自己的感受","提出一个保持联系的小安排"),
                w("miss","想念","v.","I miss having dinner with my friends."),
                w("familiar","熟悉的","adj.","A familiar voice helps when everything around me feels new."),
                w("memory","回忆","n.","One happy memory is cooking with my cousin after school."),
                w("comfort","安慰；慰藉","n.","That weekly call gives me comfort because we can talk normally."),
                w("routine","日常惯例","n.","Our old routine was simple, but I enjoyed it."),
                w("keep","保持","v.","Could we keep in touch with a short call on Sundays?"))
            4->lesson(level,"Declining a family or friend invitation warmly while setting a practical boundary",
                "a friend who can discuss a declined invitation without pressuring the learner","a learner explaining a preference and proposing an acceptable alternative",
                "Practise tactful refusal, acknowledging another perspective, and conditional alternatives. Distinguish wanting time alone from rejecting a relationship. Ask rather than guess when an explanation is ambiguous.",
                listOf("礼貌说明自己的时间和意愿","承认对方的期待而不勉强答应","提出自己能够接受的替代安排"),
                w("expectation","期待；预期","n.","I understand the expectation, but I can't promise to visit every weekend."),
                w("privacy","隐私；私人空间","n.","I value our friendship, and I also need some privacy after work."),
                w("support","支持","v.","You can support me by asking before making plans for both of us."),
                w("pressure","压力","n.","I feel less pressure when we agree on a plan together."),
                w("compromise","折中安排","n.","A shorter visit could be a compromise if that works for you."),
                w("respect","尊重","v.","I respect your wish to meet, though tonight doesn't work for me."))
            5->lesson(level,"Reconnecting with a friend whose preferred way of staying in touch has changed",
                "an old friend willing to clarify different communication preferences","a learner checking an interpretation and negotiating a workable way to keep in touch",
                "Practise hedging an interpretation, expressing a reservation without accusation, and negotiating reciprocal arrangements. Separate observations from assumptions about motives; invite clarification and preserve uncertainty. Keep the language conversational.",
                listOf("区分观察到的变化与自己的推测","有分寸地表达顾虑并询问对方偏好","协商双方都能维持的联系方式"),
                w("assumption","假设；未经确认的想法","n.","My assumption was that you preferred fewer calls, but I should have checked."),
                w("perspective","看法；视角","n.","From your perspective, a short message may feel more personal than a scheduled call."),
                w("reassurance","使人安心的话；安慰","n.","I appreciate the reassurance, although it would help to agree on what works for us."),
                w("reciprocal","相互的；双方的","adj.","I'd like a reciprocal arrangement, rather than leaving all the planning to either of us."),
                w("reservation","保留意见；顾虑","n.","My only reservation is that a fixed weekly call might become another obligation."),
                w("accommodate","兼顾；适应","v.","Could we accommodate both preferences by sending messages and arranging a call when we want one?"))
            else->lesson(level,"Repairing a misunderstanding when a request for space was heard as a rejection",
                "a friend prepared to distinguish what was said from what was inferred","a learner refining an ambiguous statement without dismissing the other person's reaction",
                "Practise precise reformulation, acknowledging impact without claiming certainty about intent, and qualifying a statement without retracting its core meaning. Check mutual understanding and propose a concrete next step; avoid abstract lectures or displays of rare vocabulary.",
                listOf("区分原话、隐含理解和实际意图","承认对方感受并准确限定自己的意思","确认双方理解并约定具体下一步"),
                w("implication","隐含意思","n.","I can see how the implication of needing space sounded broader than I intended."),
                w("qualification","限定；补充条件","n.","Let me add one qualification: I meant an evening alone, rather than less contact in general."),
                w("affinity","亲近感；契合","n.","That difference in routine doesn't diminish the affinity I feel when we spend time together."),
                w("obligation","义务；必须做的事","n.","I'd prefer our calls to feel like a choice we share rather than an obligation."),
                w("reconcile","协调；使一致","v.","Can we reconcile your wish for a clear plan with my need for occasional flexibility?"),
                w("nuance","细微差别","n.","The nuance I missed was that you were asking for reassurance, not a promise to be available."))
        }
    }
}
