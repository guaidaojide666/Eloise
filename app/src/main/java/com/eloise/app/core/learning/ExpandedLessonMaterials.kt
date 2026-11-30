package com.eloise.app.core.learning

/** Original speaking tasks. Advanced bands demand precision, not rare-word display. */
object ExpandedLessonMaterials {
    private data class Theme(val id:String,val title:String,val partner:String,val tasks:List<String>,val cards:List<LessonWord>)
    private fun theme(id:String,title:String,partner:String,tasks:String,words:String)=Theme(id,title,partner,tasks.split('|'),words.lines().filter{it.isNotBlank()}.map{
        val p=it.trim().split('|');LessonWord(p[0],p[1],p[2],p[3])
    }).also{require(it.tasks.size==6 && it.cards.size==6)}
    private val themes=listOf(
        theme("intro","初次见面","a new neighbour at a community welcome event",
            "Exchange names and say hello|Introduce a friend and ask about everyday interests|Tell a short story about moving to a new place|Adapt your introduction between a work event and a friendly gathering|Explain which parts of your background are relevant without oversharing|Repair an unintended impression and negotiate how personally to introduce yourselves",
            """hello|你好|interj.|Hello, I'm Alex.
            friend|朋友|n.|This is my friend Sam.
            live|居住|v.|I live near the park.
            meet|见面|v.|It's nice to meet you.
            welcome|欢迎|v.|We'd like to welcome you.
            together|一起|adv.|We came here together."""),
        theme("directions","问路与路线","a local helping a visitor find a community centre",
            "Ask where the station is and understand left or right|Follow three simple steps on a walking route|Compare a bus route with a walk and explain a preference|Clarify a confusing instruction and plan around a closed road|Negotiate a route that balances access needs and limited time|Resolve two conflicting sets of directions by separating landmarks from assumptions",
            """left|左边|n.|Turn left at the shop.
            right|右边|n.|The park is on your right.
            straight|直地|adv.|Go straight ahead.
            corner|街角|n.|Meet me at the corner.
            map|地图|n.|Let's check the map.
            near|在附近|prep.|The station is near the park."""),
        theme("shopping","购物与退换","a shop assistant discussing a fictional purchase",
            "Ask for a size and a price|Compare two colours and request a different size|Explain why an item does not suit your needs|Discuss a faulty item and negotiate a workable replacement|Separate a preference from a product claim when discussing a return|Repair a dispute about what was promised without assuming a legal entitlement",
            """size|尺码|n.|Do you have my size?
            price|价格|n.|What is the price?
            colour|颜色|n.|I like this colour.
            fit|合身|v.|This jacket doesn't fit.
            receipt|收据|n.|I have the receipt.
            change|更换|v.|Can I change this for a larger one?"""),
        theme("restaurant","餐厅用餐","a waiter taking a fictional dinner order",
            "Ask for water and choose one dish|Order two dishes and ask what is in them|Explain a dietary preference and clarify an ingredient|Tactfully resolve an order mix-up while preserving the meal plan|Distinguish a dietary request from a guarantee and check uncertainty|Repair an ambiguous menu description and negotiate an alternative without blame",
            """menu|菜单|n.|Could I see the menu?
            water|水|n.|Water, please.
            dish|一道菜|n.|Which dish would you suggest?
            rice|米饭|n.|I'd like some rice.
            spicy|辣的|adj.|Is it spicy?
            bill|账单|n.|Could we have the bill?"""),
        theme("transport","公共交通","a fellow traveller at a fictional bus terminal",
            "Ask for a bus number and a ticket|Ask about departure time and a return ticket|Explain a missed connection and compare alternatives|Reorganise a journey after a cancellation|Negotiate a plan with uncertain connections and different priorities|Reconcile contradictory announcements while clearly distinguishing facts from predictions",
            """bus|公共汽车|n.|Where is the bus?
            ticket|车票|n.|One ticket, please.
            train|火车|n.|The train leaves at ten.
            stop|车站|n.|Is this my stop?
            return|往返的|adj.|I'd like a return ticket.
            delay|延误|n.|There is a short delay."""),
        theme("wellbeing","身体与休息","a friend discussing a fictional tired day, without diagnosing illness",
            "Say that you are tired and need water|Describe sleep and simple daily habits|Explain how a busy week has affected your routine|Discuss competing demands and propose realistic rest plans|Express uncertainty about causes without giving medical advice|Respond sensitively to unsolicited advice and define what support would actually help",
            """tired|疲倦的|adj.|I'm tired today.
            sleep|睡眠|n.|I need more sleep.
            rest|休息|n.|Let's have a rest.
            walk|散步|n.|A short walk sounds good.
            habit|习惯|n.|I'm changing one habit.
            energy|精力|n.|I have more energy this morning."""),
        theme("hobby","兴趣与练习","a friend planning a low-pressure hobby session",
            "Name a hobby and say what you like|Describe when and how often you practise|Tell a story about learning a new skill|Compare learning alone with joining a group|Discuss motivation and the tension between enjoyment and progress|Challenge a narrow definition of talent while acknowledging differences in opportunity",
            """music|音乐|n.|I like music.
            draw|画画|v.|I draw in the evening.
            game|游戏|n.|Let's try a new game.
            practice|练习|n.|A little practice helps.
            enjoy|享受；喜欢|v.|I enjoy making things.
            skill|技能|n.|I'd like to learn a new skill."""),
        theme("weather","天气与安排","a friend arranging a fictional outdoor afternoon",
            "Say whether it is hot or cold|Describe today's weather and choose what to wear|Explain why a forecast changed your plans|Agree a backup plan for uncertain weather|Weigh forecast uncertainty against costs of cancelling an event|Clarify what a forecast can justify without presenting probability as certainty",
            """rain|雨|n.|The rain is heavy.
            sunny|晴朗的|adj.|It's sunny today.
            cold|冷的|adj.|It's cold outside.
            warm|温暖的|adj.|Take a warm coat.
            cloud|云|n.|I can see a dark cloud.
            forecast|天气预报|n.|Let's check the forecast."""),
        theme("study","学习与合作","a study partner organising a fictional group assignment",
            "Name a subject and ask for a book|Describe a timetable and ask for simple help|Explain a study difficulty and propose a practice routine|Negotiate group responsibilities and a deadline|Discuss unequal workload while acknowledging different constraints|Repair a disagreement about academic contribution by defining concrete standards",
            """book|书|n.|I need this book.
            class|课|n.|My class starts at nine.
            learn|学习|v.|I'd like to learn more.
            question|问题|n.|I have a question.
            explain|解释|v.|Could you explain that again?
            deadline|截止时间|n.|We can agree on a deadline."""),
        theme("digital","数字生活","a friend helping with a fictional app, using no real credentials",
            "Say that an app does not open|Describe simple steps for changing a setting|Explain a technical problem in a clear sequence|Compare convenience with privacy in an app feature|Negotiate which personal data a feature actually needs|Challenge an apparently neutral default while separating usability from informed consent",
            """screen|屏幕|n.|The screen is dark.
            button|按钮|n.|Press this button.
            message|消息|n.|I can't find the message.
            save|保存|v.|Remember to save your work.
            setting|设置|n.|Let's check this setting.
            private|私人的|adj.|I'd like to keep that private."""),
        theme("environment","环境与日常选择","a neighbour planning a fictional community clean-up",
            "Name objects to put in a bin|Describe one way to save water at home|Compare two small changes and explain their benefits|Negotiate practical responsibilities for a clean-up|Discuss trade-offs between individual action and shared infrastructure|Expose a false choice in an environmental proposal and offer a qualified alternative",
            """water|水|n.|Let's save some water.
            paper|纸|n.|Put the paper here.
            clean|清理|v.|We can clean this area.
            waste|浪费；废物|n.|We can reduce waste.
            reuse|重复使用|v.|Can we reuse this bag?
            share|共用|v.|We can share the tools."""),
        theme("neighbour","邻里协商","a neighbour discussing shared space in a fictional building",
            "Greet a neighbour and ask for quiet|Make a simple request about noise or shared space|Explain a recurring problem with one concrete example|Negotiate quiet hours while respecting different routines|Distinguish reasonable boundaries from assumptions about intent|Reframe a conflict over shared space so that a face-saving agreement becomes possible",
            """noise|噪声|n.|The noise is quite loud.
            quiet|安静的|adj.|Could we keep it quiet?
            door|门|n.|Please close the door.
            space|空间|n.|We share this space.
            neighbour|邻居|n.|My neighbour is helpful.
            agree|同意；商定|v.|Can we agree on a time?"""),
        theme("budget","预算与选择","a friend planning a fictional shared purchase",
            "Say a price and a simple budget|Compare the cost of two everyday items|Explain a saving goal and one compromise|Negotiate how to split a fictional shared expense|Discuss fairness when equal contributions have unequal effects|Reconcile competing definitions of value without turning preferences into objective facts",
            """cost|花费|v.|How much does it cost?
            cheap|便宜的|adj.|This option is cheap.
            spend|花钱|v.|I don't want to spend more.
            save|节省|v.|We can save a little.
            budget|预算|n.|My budget is small.
            fair|公平的|adj.|That sounds fair to me."""),
        theme("event","邀请与活动","a friend organising a fictional birthday gathering",
            "Invite a friend and name a time|Accept or decline an invitation politely|Explain a change of plan and suggest an alternative|Resolve conflicting preferences for a small event|Negotiate an inclusive plan under time and budget constraints|Decline an implicit social obligation tactfully while preserving the relationship",
            """party|聚会|n.|The party is on Saturday.
            invite|邀请|v.|I'd like to invite you.
            bring|带来|v.|Can I bring a friend?
            plan|计划|n.|Let's make a simple plan.
            busy|忙碌的|adj.|I'm busy that evening.
            instead|作为替代|adv.|Could we meet on Sunday instead?"""),
        theme("news","新闻与信息","a friend discussing an invented community news report",
            "Name a simple event and say where it happened|Retell the main point of a short invented report|Separate a reported fact from a personal opinion|Compare two fictional accounts and ask what evidence is missing|Qualify a conclusion when sources disagree or use selective framing|Reconstruct a disputed claim without amplifying unverified details or implying false equivalence",
            """news|新闻|n.|Did you see the news?
            report|报道|n.|I read a short report.
            fact|事实|n.|Let's check that fact.
            source|来源|n.|What is the source?
            opinion|观点|n.|That's my opinion.
            evidence|证据|n.|We need more evidence."""),
        theme("conflict","意见与分歧","a friend discussing a fictional shared decision",
            "Say yes or no and give a simple preference|Disagree politely about a small plan|Explain your reason and acknowledge the other view|Find a compromise when priorities conflict|Identify an unspoken assumption and test it respectfully|Reformulate a polarised disagreement while preserving substantive differences",
            """think|认为|v.|I think we should wait.
            prefer|更喜欢|v.|I prefer the first idea.
            reason|原因|n.|I have one reason.
            listen|听|v.|I'd like to listen first.
            choice|选择|n.|We have another choice.
            compromise|折中方案|n.|Can we find a compromise?"""),
        theme("presentation","介绍与演示","a supportive audience member for a fictional short talk",
            "Introduce one everyday object|Explain how to do a simple task in three steps|Give a short recommendation with reasons|Handle a question that challenges your example|Adapt a nuanced explanation to a mixed-knowledge audience|Answer a loaded question while acknowledging uncertainty and preserving the central argument",
            """show|展示|v.|Let me show you.
            first|首先|adv.|First, open the box.
            example|例子|n.|Here's a simple example.
            point|要点|n.|That's my main point.
            detail|细节|n.|I can explain that detail.
            audience|听众|n.|Think about your audience."""),
        theme("culture","文化与误解","a friend comparing fictional social customs without stereotypes",
            "Name a food or celebration you like|Describe a simple greeting or family custom|Explain a surprising experience without generalising|Repair a misunderstanding about a social invitation|Discuss variation within a community and avoid treating one experience as a rule|Question a cultural explanation sensitively while acknowledging uncertainty and personal perspective",
            """visit|拜访|v.|I'd like to visit a friend.
            gift|礼物|n.|I brought a small gift.
            custom|习俗|n.|Can you explain this custom?
            polite|礼貌的|adj.|Is that a polite way to ask?
            different|不同的|adj.|People have different habits.
            respect|尊重|v.|I respect your choice.""")
    )
    val topics get()=themes.map{it.id to it.title}
    private val focus=listOf(
        "Use one short clause at a time, familiar present-tense patterns and concrete choices. Accept single-word answers and model a short usable phrase.",
        "Use short connected everyday sentences, basic past/future forms and simple requests. Check one practical detail at a time.",
        "Connect reasons and events, narrate briefly and repair misunderstandings with everyday language. Support opinions with one concrete example.",
        "Develop an explanation, compare trade-offs and negotiate a conditional solution. Practise tactful disagreement and clear turn-taking.",
        "Qualify claims, manage register and respond flexibly to implicit assumptions. Make uncertainty explicit and distinguish intentions from effects.",
        "Reformulate nuanced arguments, handle implication and ambiguity and repair delicate disagreements with precision. Use natural ordinary words where appropriate, not ornate vocabulary."
    )
    fun plans(level:Int):List<LessonPlan>{require(level in 1..6);return themes.map{t->
        val goals=when(level){
            1->listOf("说出场景中的基本需要","听懂并回应一个简单选择","用简短礼貌表达结束交流")
            2->listOf("说明具体安排或偏好","补充时间、原因或一个细节","确认双方下一步")
            3->listOf("有条理地说明经历或理由","询问并修正一处不清楚的信息","总结协商后的选择")
            4->listOf("解释冲突及其具体影响","比较替代方案并提出条件","回应分歧并确认可行安排")
            5->listOf("区分事实、推断与不确定部分","根据对方立场调整表达语气","提出兼顾限制的具体方案")
            else->listOf("识别并委婉修正隐含前提","准确重述复杂分歧而不歪曲对方","给出有保留且可核对的结论")
        }
        LessonPlan("${t.id}_$level",t.title,t.tasks[level-1],t.partner,
            "a learner taking part in this fictional everyday conversation",goals,t.cards,level,
            focus[level-1]+" Focus on this task: "+t.tasks[level-1]+". Use invented names, amounts and events. Do not request real sensitive details or give professional advice.").validated()
    }}
}
