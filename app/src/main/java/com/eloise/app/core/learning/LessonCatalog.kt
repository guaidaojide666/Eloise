package com.eloise.app.core.learning

enum class LessonTopic(val id:String,val label:String) {
    CAFE("cafe","点单"), WEEKEND("weekend","周末"), WORK("work","工作"), INTERVIEW("interview","面试"), HOTEL("hotel","住宿"), FAMILY("family","亲友")
}

/** Original practice materials, editorially grouped into six bands; not a certified CEFR corpus. */
object LessonCatalog {
    private fun w(word:String,meaning:String,pos:String,example:String)=LessonWord(word,meaning,pos,example)
    private fun plan(theme:String,level:Int,title:String,scene:String,ai:String,learner:String,focus:String,
        goals:List<String>,vararg words:LessonWord)=LessonPlan("${theme}_$level",title,scene,ai,learner,goals,words.toList(),level,focus).validated()

    fun plans(level:Int):List<LessonPlan> {
        require(level in 1..6){"课程难度需为 A1–C2"}
        return listOf(cafe(level),weekend(level),work(level),interview(level),hotel(level),FamilyLessonMaterials.plan(level))+ExpandedLessonMaterials.plans(level)
    }

    private fun hotel(level:Int)=when(level) {
        1->plan("hotel",level,"旅行住宿","Checking in for one night at a small hotel",
            "a patient receptionist offering one simple question at a time","a guest checking in with a made-up name",
            "Practise 'My name is ...', 'One night, please' and short requests for a room or key. Accept one-word answers and model one short phrase when needed.",
            listOf("说出练习用姓名","说明想住几晚","礼貌询问房间和钥匙"),
            w("room","房间","n.","A room, please."),w("name","名字","n.","My name is Alex."),
            w("night","一晚；夜晚","n.","One night, please."),w("key","钥匙","n.","My key, please."),
            w("one","一；一个","num.","One room, please."),w("please","请","adv.","The key, please."))
        2->plan("hotel",level,"旅行住宿","Confirming a booking and basic arrangements on arrival",
            "a helpful receptionist explaining simple hotel arrangements","a guest confirming a fictional booking and asking practical questions",
            "Practise 'I have a booking', 'Is ... included?' and simple questions about where and when. Confirm one arrangement at a time using short everyday sentences.",
            listOf("确认练习中的预订","询问早餐和房间位置","说明安静偏好及离店时间"),
            w("booking","预订","n.","I have a booking for two nights."),
            w("passport","护照","n.","I have my passport here."),
            w("breakfast","早餐","n.","What time is breakfast?"),
            w("floor","楼层","n.","Which floor is my room on?"),
            w("quiet","安静的","adj.","I'd like a quiet room, please."),
            w("leave","离开","v.","Can I leave at eleven?"))
        3->plan("hotel",level,"旅行住宿","Comparing two room options and checking what the price covers",
            "a receptionist explaining two fictional room options","a guest comparing practical needs before confirming a room",
            "Practise comparisons, reasons with 'because', and clarification of an extra charge. Summarize the option chosen and check understanding before confirming.",
            listOf("比较两个房间并解释偏好","问清包含的服务与额外费用","确认行李安排后总结选择"),
            w("available","可提供的","adj.","Is a room away from the road available tonight?"),
            w("include","包含","v.","Does that price include breakfast, or do I pay separately?"),
            w("charge","收费；费用","n.","Is there an extra charge if I arrive before midday?"),
            w("luggage","行李","n.","Could I leave my luggage here until the room is ready?"),
            w("distance","距离","n.","The distance from the station matters because I have a heavy bag."),
            w("confirm","确认","v.","Could you confirm the total before I choose that room?"))
        4->plan("hotel",level,"旅行住宿","Explaining a noisy room and agreeing on a practical alternative",
            "a duty manager helping a guest discuss a room problem","a guest describing a disturbance and considering workable alternatives",
            "Practise a tactful complaint, a concrete explanation of impact and conditional requests. Compare alternatives, state what would be acceptable, and confirm the next step without assuming compensation is owed.",
            listOf("礼貌描述房间问题及其影响","比较可接受的替代处理","确认下一步和需要等待的部分"),
            w("disturbance","干扰；打扰","n.","The disturbance kept me awake, although I know some noise is outside your control."),
            w("maintenance","维修；维护","n.","If maintenance cannot check it tonight, could we discuss another room?"),
            w("replacement","替换；替代的东西","n.","A replacement room would help, provided it is away from the building work."),
            w("refund","退款","n.","If neither option works, could we discuss whether a partial refund is possible?"),
            w("acceptable","可接受的","adj.","Moving tomorrow would be acceptable if there is a quieter option for tonight."),
            w("resolve","解决","v.","I'd like to resolve this before making any plans for the rest of my stay."))
        5->plan("hotel",level,"旅行住宿","Clarifying a room-feature mismatch and negotiating a conditional arrangement",
            "a manager explaining which arrangements can be confirmed and which remain uncertain","a guest discussing a discrepancy between a fictional room description and the room provided",
            "Practise hedging, distinguishing a preference from an assurance, and making conditional proposals. Acknowledge practical constraints while asking for precise confirmation rather than vague reassurance. Keep the exchange natural.",
            listOf("具体说明描述与实际之间的差异","区分已确认安排和暂定安排","提出有条件的方案并核对理解"),
            w("discrepancy","差异；不一致","n.","The discrepancy is about the workspace in the description, rather than the room's overall size."),
            w("assurance","明确的保证；使人安心的说明","n.","I appreciate the assurance, but could you explain which part of the arrangement is confirmed?"),
            w("provisional","暂定的","adj.","I'm happy to accept a provisional arrangement while you check whether the other room is suitable."),
            w("constraint","限制条件","n.","I understand the staffing constraint, though I still need to know when someone can check the room."),
            w("comparable","可比较的；相当的","adj.","A comparable room would need a usable desk, even if the view were different."),
            w("clarify","澄清","v.","Could we clarify whether tomorrow's move is confirmed or simply the option you hope to offer?"))
        else->plan("hotel",level,"旅行住宿","Repairing a misunderstanding about a quiet-room request and agreeing on explicit next steps",
            "a manager distinguishing a recorded preference from a confirmed arrangement","a guest diplomatically reconciling two accounts of a fictional booking conversation",
            "Practise precise reformulation, qualification and diplomatic repair when two people interpret an earlier conversation differently. Separate an implication from an explicit undertaking, preserve uncertainty, and negotiate observable next steps instead of displaying rare vocabulary.",
            listOf("区分原话、推断和双方各自的理解","委婉修正隐含前提而不扩大冲突","协商可核对的安排及未确定事项"),
            w("implication","隐含意思","n.","The implication I took from 'quiet' was limited street noise, rather than complete silence throughout the building."),
            w("understanding","理解；达成的认识","n.","My understanding was that the room change had been confirmed, not merely noted as a preference."),
            w("explicit","明确的","adj.","Could we make explicit which arrangements are confirmed and which still depend on tomorrow's availability?"),
            w("reconcile","协调；使一致","v.","I'd like to reconcile what was discussed at reception with the message I received afterwards."),
            w("assumption","假设；未经确认的想法","n.","That assumption may explain the misunderstanding, but it doesn't establish what either of us actually agreed to."),
            w("remedy","补救办法","n.","A useful remedy would address the interrupted rest while remaining practical for the staff on duty."))
    }.let{it.copy(languageFocus=it.languageFocus+
        " This is fictional hotel practice. Use made-up names, dates, prices and booking details; never request real passport or payment numbers. Do not present invented hotel policies or legal rights as facts.").validated()}

    private fun interview(level:Int)=when(level) {
        1->plan("interview",level,"求职面试","A first short introduction for a shop assistant role",
            "a patient interviewer using one simple question at a time","a first-time applicant giving a short introduction",
            "Practise 'I am', 'I can' and simple present-tense statements about a skill and availability. Accept short answers and model one useful sentence at a time. Examples are fictional practice material, not the learner's biography; never invent qualifications or experience.",
            listOf("简短介绍自己","说出一项能做的事","说明可以工作的时间"),
            w("name","名字","n.","My name is Alex."),w("work","工作","v.","I can work on Monday."),
            w("help","帮助","v.","I can help customers."),w("learn","学习","v.","I can learn new tasks."),
            w("time","时间","n.","What time does work start?"),w("team","团队","n.","I like working in a team."))
        2->plan("interview",level,"求职面试","An entry-level service interview about a simple past experience and work availability",
            "a friendly interviewer checking everyday skills and a work schedule","an applicant describing basic experience and asking about training",
            "Use short present and past statements, a simple reason with 'because', and polite questions about training or shifts. Follow up on details the learner supplies; do not invent experience, dates or achievements. Allow an explicitly fictional example if the learner prefers.",
            listOf("介绍一段简单经历","举例说明一项长处","询问培训并确认工作时间"),
            w("experience","经历；经验","n.","I have some experience helping in a family shop."),
            w("customer","顾客","n.","I listen carefully when a customer needs help."),
            w("shift","班次","n.","Could you tell me when the morning shift starts?"),
            w("reliable","可靠的","adj.","I am reliable and usually arrive early."),
            w("practice","练习","v.","I practice English with short conversations every day."),
            w("available","有空的；可到岗的","adj.","I am available to start work next month."))
        3->plan("interview",level,"求职面试","A first-round interview where the applicant explains one practical example of learning or teamwork",
            "an interviewer asking clear follow-ups about an example","an applicant connecting a strength to a specific experience",
            "Practise a short connected answer with a situation, an action and a result. Use reasons and concrete examples, then respond to one follow-up. Only discuss experience the learner supplies; label hypothetical examples clearly and never fabricate achievements or numerical outcomes.",
            listOf("用具体例子说明一项长处","讲清遇到的问题和采取的做法","回应追问并说明学到什么"),
            w("strength","长处","n.","One strength I can offer is staying calm when a plan changes."),
            w("example","例子","n.","For example, I helped a teammate finish a task before our deadline."),
            w("challenge","挑战","n.","The main challenge was learning the system while helping customers."),
            w("prepare","准备","v.","To prepare, I tried a few common tasks before the busy shift."),
            w("improve","改进；提高","v.","I would like to improve how I explain technical steps to others."),
            w("feedback","反馈","n.","After I asked for feedback, I changed the way I checked my work."))
        4->plan("interview",level,"求职面试","A project interview that probes an applicant's contribution, constraints and response to changing requirements",
            "an interviewer distinguishing the applicant's actions from the team's work","an applicant explaining a project choice and reflecting on the outcome",
            "Practise connected answers that distinguish personal contribution from team results. Explain a constraint, the choice made and a limitation of the outcome. Handle follow-up questions and clarify vague prompts naturally. Use only learner-supplied or explicitly hypothetical details; do not fabricate metrics or credentials.",
            listOf("区分自己的贡献与团队成果","解释限制条件和选择理由","回应追问并反思一种改进"),
            w("contribution","贡献","n.","My main contribution was making the handover clear enough for another team to use."),
            w("constraint","限制条件","n.","The biggest constraint was that the deadline stayed fixed while the requirements changed."),
            w("initiative","主动采取的行动","n.","I took the initiative to check the assumptions before asking the team to restart."),
            w("adapt","调整；适应","v.","I had to adapt my explanation when I realized that our teams used different terms."),
            w("outcome","结果","n.","The outcome was useful, although I would handle the early communication differently next time."),
            w("clarify","澄清","v.","Could I clarify which part of that example you would like me to explain?"))
        5->plan("interview",level,"求职面试","An experienced applicant discussing an ambiguous project decision and assessing mutual fit with a hiring manager",
            "a hiring manager exploring judgment, accountability and working practices","an experienced applicant qualifying an example and asking about team expectations",
            "Practise qualifying a claim, distinguishing evidence from hindsight and asking tactful questions about mutual fit. Explain the limits of personal authority and acknowledge another perspective. Keep answers natural and specific, with no invented experience, credentials or achievements; hypothetical details must be identified as such.",
            listOf("区分当时证据与事后判断","说明决策理由及责任边界","通过具体追问了解岗位匹配"),
            w("accountability","责任的明确与承担","n.","I can explain my accountability for the decision without taking credit for the whole team's result."),
            w("judgment","判断","n.","My judgment was based on the information we had, rather than on how the result looks now."),
            w("evidence","证据；依据","n.","The evidence suggested that a smaller trial would be more useful than an immediate rollout."),
            w("alignment","目标与理解的一致","n.","We needed alignment on the purpose of the project before negotiating the delivery date."),
            w("assumption","假设","n.","The assumption I would challenge is that an early success proves the process is repeatable."),
            w("fit","匹配程度","n.","I would assess the fit by asking how the team handles respectful disagreement in practice."))
        else->plan("interview",level,"求职面试","A senior interview involving precise attribution, uncertain counterfactuals and a clearly stated hypothetical change",
            "a senior interviewer using fair, explicitly hypothetical follow-ups to test precise reasoning","an experienced applicant examining a premise before making a carefully bounded claim",
            "Practise precise reformulation, diplomatic challenge and calibrated uncertainty when a follow-up changes an assumption. Separate recommending from deciding and distinguish correlation from a defensible causal claim. Prioritize natural spoken precision over rare-word display. Never invent the learner's credentials or measurable achievements, and do not judge actual hiring eligibility.",
            listOf("澄清问题边界和隐含假设","准确归因并保留不能确定的部分","委婉修正前提后给出有分寸的回答"),
            w("attribution","归因","n.","That attribution would go too far, because several changes happened alongside the decision I made."),
            w("counterfactual","反事实情形","n.","The counterfactual is uncertain, so I would not claim that our approach was the only workable one."),
            w("reservation","保留意见","n.","My reservation is about the breadth of the claim, rather than the team's effort or intentions."),
            w("calibrate","审慎调整","v.","I would calibrate the level of detail to what the interviewer actually needs to assess."),
            w("distinction","区别","n.","The distinction I would draw is between recommending a course of action and having authority to approve it."),
            w("scope","范围","n.","Before I answer, could we agree on the scope of the role in that hypothetical situation?"))
    }

    private fun cafe(level:Int)=when(level) {
        1->plan("cafe",level,"在咖啡店点单","Ordering one drink at a quiet cafe counter",
            "a patient barista who offers one simple choice at a time","a customer ordering a drink",
            "Use short requests with 'A ..., please' and 'I want ...'. Offer either/or choices and allow short answers.",
            listOf("说出想喝什么","选择冷饮或热饮","礼貌地完成点单"),
            w("coffee","咖啡","n.","A coffee, please."),w("tea","茶","n.","I want tea, please."),
            w("water","水","n.","Some water, please."),w("hot","热的","adj.","Hot tea, please."),
            w("cold","冷的","adj.","I want cold water."),w("please","请","adv.","One tea, please."))
        2->plan("cafe",level,"在咖啡店点单","Ordering a drink with a size and simple preferences at a neighborhood cafe",
            "a friendly cafe barista","a customer ordering a drink",
            "Practise 'I'd like ...', 'Can I have ...?' and simple preferences with 'with' or 'without'. Keep turns short.",
            listOf("说出想点的饮品","说明大小和配料偏好","礼貌地确认订单"),
            w("coffee","咖啡","n.","I'd like a coffee, please."),w("menu","菜单","n.","Can I see the menu?"),
            w("milk","牛奶","n.","I'd like some milk in my coffee."),w("sugar","糖","n.","No sugar, please."),
            w("small","小的","adj.","A small cup is fine."),w("please","请","adv.","A coffee, please."))
        3->plan("cafe",level,"在咖啡店点单","Choosing a drink and checking a practical dietary preference at a busy cafe",
            "a barista explaining the menu and available alternatives","a customer comparing drinks before ordering",
            "Practise polite clarification, comparisons, and reasons with 'because'. Check understanding before confirming an order.",
            listOf("比较两种饮品并说出理由","询问一种配料或替代选项","说明堂食或外带并确认订单"),
            w("recommend","推荐","v.","Which drink would you recommend for someone who likes less sugar?"),
            w("ingredient","配料；成分","n.","Is milk an ingredient in this drink?"),
            w("alternative","替代选项","n.","Do you have an alternative to dairy milk?"),
            w("strong","浓的","adj.","I prefer strong coffee because I like the taste."),
            w("takeaway","外带的","adj.","Could I get this in a takeaway cup?"),
            w("confirm","确认","v.","Could you confirm that this is the drink without sugar?"))
        4->plan("cafe",level,"在咖啡店点单","Resolving an order mix-up politely while considering available substitutes",
            "a cafe supervisor helping resolve an incorrect order","a customer explaining a mix-up and proposing a solution",
            "Practise tactful complaints, conditional requests and a clear explanation of cause and effect. Negotiate a workable solution.",
            listOf("礼貌说明订单与预期不符之处","解释需求并讨论可接受的替代","商量处理方式并确认解决结果"),
            w("preference","偏好","n.","My preference was for oat milk, but this seems to contain dairy."),
            w("substitute","替代品","n.","If oat milk has run out, what substitute could you offer?"),
            w("available","可提供的","adj.","I'd be happy with a smaller size if that's what's available."),
            w("apologize","道歉","v.","I appreciate that you took the time to apologize for the mix-up."),
            w("refund","退款","n.","If a replacement isn't possible, could we arrange a refund?"),
            w("resolve","解决","v.","I'd like to resolve this without holding up the queue."))
        5->plan("cafe",level,"在咖啡店点单","Discussing a cafe's reusable-cup policy and balancing convenience with waste reduction",
            "a cafe manager considering feedback about a new cup policy","a regular customer offering a balanced suggestion",
            "Practise hedging, acknowledging another perspective, and qualifying recommendations. Keep the discussion conversational and specific.",
            listOf("解释杯子政策对顾客的实际影响","权衡方便程度与减少浪费","提出有条件的建议并回应顾虑"),
            w("sustainable","可持续的","adj.","A sustainable policy still needs to work for customers who forget their cups."),
            w("incentive","激励措施","n.","A small discount might be a better incentive than an extra charge."),
            w("convenience","便利","n.","I can see why convenience matters to people on their way to work."),
            w("feasible","可行的","adj.","Would a returnable-cup scheme be feasible during the morning rush?"),
            w("reluctant","不太愿意的","adj.","Some customers may be reluctant to pay a deposit until the system is clearer."),
            w("perspective","角度；看法","n.","From the staff's perspective, a simpler system might be easier to maintain."))
        else->plan("cafe",level,"在咖啡店点单","Negotiating how a cafe should communicate sourcing claims without overstating what it can verify",
            "an independent cafe owner revising the wording on the menu","a regular customer helping scrutinize the wording fairly",
            "Practise precise qualification, tactful challenge and reformulation. Distinguish a verifiable claim from an implication without sounding legalistic.",
            listOf("区分菜单宣传与能够证实的事实","委婉追问表述中的模糊之处","共同改写一项准确且自然的说明"),
            w("provenance","来源；产地记录","n.","Could we describe the coffee's provenance without implying that every supplier has been audited?"),
            w("transparency","透明度","n.","For me, transparency means acknowledging the gaps as well as sharing what we know."),
            w("caveat","限定说明；保留条件","n.","That claim seems fair, provided the caveat is visible rather than buried in small print."),
            w("substantiate","证实；提供依据","v.","How much of that statement can the cafe actually substantiate?"),
            w("ambiguity","歧义；含糊之处","n.","The ambiguity comes from calling the whole range ethical when the evidence covers only one supplier."),
            w("nuance","细微差别","n.","We should preserve that nuance while keeping the menu easy to read."))
    }

    private fun weekend(level:Int)=when(level) {
        1->plan("weekend",level,"一起安排周末","Two friends making one simple plan for today",
            "a friend suggesting a time and a place using short sentences","a friend choosing an activity",
            "Use 'Let's ...', 'I like ...', simple times and places. Accept short phrases and model a short complete sentence.",
            listOf("说出想做什么","选一个见面地点","约定简单的见面时间"),
            w("walk","散步","v.","Let's walk in the park."),w("park","公园","n.","I like this park."),
            w("meet","见面","v.","Let's meet at two."),w("free","有空的","adj.","I am free today."),
            w("today","今天","adv.","Let's go today."),w("friend","朋友","n.","My friend can come."))
        2->plan("weekend",level,"一起安排周末","Two friends arranging an easy weekend outing and checking the weather",
            "a friend arranging a simple outing","a friend sharing a preference and checking details",
            "Practise 'going to', invitations, times and simple reasons with 'because'. Agree on a concrete plan.",
            listOf("邀请朋友参加一项活动","说明时间和出行方式","根据天气商量简单备选安排"),
            w("weekend","周末","n.","Are you free this weekend?"),w("visit","参观；拜访","v.","I'm going to visit the museum."),
            w("weather","天气","n.","Let's check the weather before we go."),w("ticket","票","n.","How much is a ticket?"),
            w("bus","公共汽车","n.","We can take the bus at ten."),w("together","一起","adv.","Let's have lunch together."))
        3->plan("weekend",level,"一起安排周末","Two friends comparing ways to spend a relaxing weekend on a limited budget",
            "a friend comparing weekend ideas with you","a friend explaining preferences and making a plan",
            "Practise comparisons, suggestions and reasons. Use 'would rather' or 'prefer' and a simple conditional backup plan.",
            listOf("比较两种周末活动","解释个人偏好和预算","商量一个双方都喜欢的安排"),
            w("plan","计划","n.","My plan is to spend the morning outdoors."),w("relax","放松","v.","I'd rather relax somewhere quiet after a busy week."),
            w("invite","邀请","v.","Shall we invite a friend to join us?"),w("prefer","更喜欢","v.","I prefer the park because it won't be crowded."),
            w("budget","预算","n.","My budget is fifty dollars for the whole day."),w("explore","探索；逛逛","v.","If it stays dry, we could explore a new neighborhood."))
        4->plan("weekend",level,"一起安排周末","Friends adjusting a weekend plan when the forecast changes and someone has limited time",
            "a friend trying to accommodate different needs","a friend proposing a flexible revised plan",
            "Practise hypothetical alternatives, concessions with 'although', and tactful negotiation. Explain the practical consequences of each option.",
            listOf("解释临时变化对安排的影响","权衡不同朋友的时间和需求","提出折中方案与备用安排"),
            w("forecast","天气预报","n.","Although the forecast looks uncertain, we don't have to cancel everything."),
            w("flexible","灵活的","adj.","We could keep the afternoon flexible in case the weather improves."),
            w("alternative","备选方案","n.","An indoor exhibition would be a practical alternative to the hike."),
            w("compromise","折中；妥协","v.","Could we compromise by meeting earlier and leaving the evening free?"),
            w("reservation","预订","n.","If we change the reservation now, we can avoid the cancellation fee."),
            w("priority","优先事项","n.","Our priority should be finding something everyone can actually attend."))
        5->plan("weekend",level,"一起安排周末","Friends negotiating a group trip while balancing cost, accessibility and different expectations",
            "a friend coordinating a group with competing preferences","a friend proposing an inclusive plan without putting anyone on the spot",
            "Practise tactful disagreement, hedged proposals and balancing several constraints. Draw out preferences without pressing for private details.",
            listOf("概括几种需求之间的冲突","委婉提出包容不同需求的安排","明确取舍并征求对方案的反馈"),
            w("accessible","便于到达或使用的","adj.","We should choose somewhere accessible without assuming everyone can manage a long walk."),
            w("constraint","限制条件","n.","Travel time is a real constraint for anyone who needs to be home by six."),
            w("inclusive","照顾不同需求的","adj.","An inclusive plan could let people join for just one part of the day."),
            w("expectation","期望","n.","Perhaps we should clarify the main expectation before we book anything."),
            w("tentative","暂定的","adj.","Could we agree on a tentative plan and confirm the details tomorrow?"),
            w("accommodate","兼顾；照顾","v.","Two shorter activities might accommodate more people than one full-day trip."))
        else->plan("weekend",level,"一起安排周末","Friends resolving a subtle misunderstanding about an invitation without making the conversation confrontational",
            "a friend who interpreted a tentative invitation as a firm commitment","a friend clarifying intentions while preserving the relationship",
            "Practise repairing an implication, acknowledging face concerns and reframing a disagreement. Use natural idiom sparingly and avoid assigning blame.",
            listOf("澄清一次邀请中的隐含理解差异","兼顾对方面子并表达自己的边界","重新表述一个双方认可的安排"),
            w("implication","言外之意；暗示","n.","I can see how my message carried the implication that everything was already settled."),
            w("commitment","承诺；确定安排","n.","I meant it as an idea to explore, rather than a firm commitment."),
            w("misinterpret","误解","v.","I may have left room for you to misinterpret how definite the invitation was."),
            w("tactful","得体的；委婉的","adj.","I'm trying to find a tactful way to reset the plan without dismissing the effort you've made."),
            w("reconcile","协调；调和","v.","Perhaps we can reconcile those expectations by agreeing on the afternoon and leaving dinner optional."),
            w("spontaneity","随性；自发性","n.","I'd like to keep some spontaneity without leaving anyone unsure about what we've agreed."))
    }

    private fun work(level:Int)=when(level) {
        1->plan("work",level,"协商工作安排","A new coworker asking about a simple daily task",
            "a helpful coworker giving one short instruction at a time","a new coworker asking for basic help",
            "Use present-simple statements, 'Can you help me?' and simple start/finish times. Keep instructions concrete and short.",
            listOf("说出今天要做的事","询问开始和结束时间","请求一次具体帮助"),
            w("task","任务","n.","This is my task today."),w("help","帮助","v.","Can you help me?"),
            w("start","开始","v.","We start at nine."),w("finish","完成；结束","v.","I finish at five."),
            w("time","时间","n.","What time is it?"),w("busy","忙的","adj.","I am busy now."))
        2->plan("work",level,"协商工作安排","Coworkers arranging a short meeting and dividing a simple task",
            "a helpful coworker arranging today's work","a teammate checking times and asking for help",
            "Practise simple future arrangements, 'need to' and polite requests. Confirm who will do each task and when.",
            listOf("说明要准备什么","约定一次会议的时间","确认双方各自负责的任务"),
            w("meeting","会议","n.","We have a meeting at ten."),w("prepare","准备","v.","I need to prepare the slides."),
            w("email","电子邮件","n.","Can you send me an email?"),w("tomorrow","明天","adv.","I can finish it tomorrow."),
            w("check","检查；确认","v.","Could you check the time for me?"),w("ready","准备好的","adj.","I'll be ready before lunch."))
        3->plan("work",level,"协商工作安排","Colleagues planning a small project and explaining a delay",
            "a colleague helping plan a manageable project","a teammate sharing progress and requesting support",
            "Practise present perfect for progress, reasons for a delay, and specific offers or requests. End with a clear next step.",
            listOf("说明已经完成和仍需处理的工作","解释延迟的原因并提出帮助需求","确认一个可行的下一步安排"),
            w("project","项目","n.","I've finished the first part of the project."),w("progress","进展","n.","We've made good progress since Monday."),
            w("delay","延迟","n.","There's a short delay because we're waiting for the figures."),w("support","支持；帮助","n.","I need some support with the final checks."),
            w("schedule","时间安排","n.","Could we change the schedule to allow another day?"),w("suggest","建议","v.","I suggest we review the results together tomorrow."))
        4->plan("work",level,"协商工作安排","Colleagues negotiating a realistic project deadline and sharing the workload",
            "a colleague balancing project requirements with team capacity","a teammate proposing a workable schedule",
            "Practise conditional proposals, contrasting priorities and negotiating a compromise. Give reasons instead of simply accepting or refusing.",
            listOf("说清当前优先事项和时间限制","解释安排中的取舍","提出兼顾质量与进度的方案"),
            w("priority","优先事项","n.","Testing needs to remain our first priority, even if the launch moves."),
            w("deadline","截止时间","n.","We could meet the deadline if we reduced the scope of the first release."),
            w("collaborate","合作","v.","If we collaborate on the review, we can catch problems earlier."),
            w("flexible","灵活的","adj.","The delivery date is flexible, but the quality requirements aren't."),
            w("balance","兼顾；平衡","v.","We need to balance the client's expectations with the team's capacity."),
            w("compromise","折中方案","n.","A smaller first release might be a reasonable compromise."))
        5->plan("work",level,"协商工作安排","A project team reassessing scope after a late request from another department",
            "a project lead weighing a late request and its consequences","a colleague making a qualified recommendation to the project lead",
            "Practise evaluating assumptions, qualifying certainty and arguing for a recommendation with acknowledged trade-offs. Avoid unsupported guarantees.",
            listOf("澄清新需求与原计划之间的依赖","评估资源和风险而非直接承诺","提出带条件的建议并确认责任边界"),
            w("scope","范围","n.","Before we expand the scope, we should agree on what can move out of this release."),
            w("dependency","依赖条件","n.","The external review is a dependency we can't simply work around."),
            w("contingency","应变安排","n.","We need a contingency in case the approval takes longer than expected."),
            w("allocate","分配","v.","We could allocate two days to a prototype, provided the other team supplies the data."),
            w("stakeholder","相关方","n.","Each stakeholder needs a clear account of what this change would displace."),
            w("justify","说明理由；证明合理","v.","The potential benefit may justify a short trial, though not an immediate commitment."))
        else->plan("work",level,"协商工作安排","Senior colleagues negotiating an ambiguous success criterion before committing to a high-stakes pilot",
            "a project sponsor seeking agreement on how a pilot will be judged","a senior colleague clarifying assumptions and negotiating defensible criteria",
            "Practise precise reformulation, diplomatic pushback and distinguishing necessary from sufficient conditions. Surface ambiguous assumptions and negotiate testable commitments.",
            listOf("指出成功标准中容易被不同理解的部分","委婉质疑证据与结论之间的跳跃","协商可核对的标准及例外处理方式"),
            w("criterion","判断标准","n.","That criterion would show adoption, but it wouldn't necessarily demonstrate a lasting benefit."),
            w("attribution","归因","n.","The attribution is less straightforward if the support team changes its process at the same time."),
            w("proportional","相称的","adj.","Any commitment should be proportional to the strength of the evidence we can realistically gather."),
            w("reconcile","协调；使一致","v.","We need to reconcile the sponsor's demand for a clear verdict with the uncertainty inherent in a small pilot."),
            w("qualification","限定条件","n.","I'd accept that wording with one qualification: the baseline must be agreed before the trial begins."),
            w("accountability","责任的明确与可追溯","n.","Clear accountability would mean naming who can revise the criteria, and under what circumstances."))
    }
}
