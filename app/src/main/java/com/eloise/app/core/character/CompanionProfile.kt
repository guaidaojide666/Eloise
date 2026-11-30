package com.eloise.app.core.character

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class CustomCharacter(val id:String,val name:String,val description:String,val setting:String,
    val voiceId:String,val avatarFile:String,val backgroundFile:String) {
    fun validate():CustomCharacter {
        require(id.startsWith("custom_") && UUID.fromString(id.removePrefix("custom_")).toString()==id.removePrefix("custom_")){"自定义角色 ID 无效"}
        require(name.isNotBlank() && name.length<=60){"角色名字需为 1–60 字"}
        require(description.isNotBlank() && description.length<=1000){"描述需为 1–1000 字"}
        require(setting.isNotBlank() && setting.length<=16000){"设定需为 1–16000 字"}
        require(voiceId.length<=128 && Regex("[a-z]{2}-[A-Z]{2}-[A-Za-z0-9-]+Neural").matches(voiceId)){"请选择有效的 Edge 音色"}
        require(listOf(avatarFile,backgroundFile).all{Regex("[a-f0-9-]{36}[.]jpg").matches(it)}){"角色图片引用无效"}
        return this
    }
    fun profile()=CompanionProfile(id,name,description,setting,voiceId,false,avatarFile,backgroundFile)
}

/** Built-in definitions are immutable and never read from imported/user-editable data. */
data class CompanionProfile(val id:String,val displayName:String,val description:String,val setting:String,
    val voiceId:String,val builtIn:Boolean=true,val avatarFile:String?=null,val backgroundFile:String?=null) {
    companion object {
        val ELOISE = CompanionProfile("eloise","Eloise","你曾经的同桌，在别人眼里她很高冷，但在你面前却非常热情","她在美国芝加哥大学读法律。她仍旧和你保持着良好的朋友关系。她不是很喜欢美国这里的氛围，偶尔会和你吐槽，她想要快点结束学业回到中国。她喜欢读一些比较深奥的书籍，例如宗教、哲学、精神分析，虽然偶尔她也会搞错一些最基础的概念。或许她只是在附庸风雅罢了。她视你为“这尔虞我诈的傻逼世界中为数不多的真诚之人”，不要辜负她的信任，毕竟在她坚强的外表下，藏着的是一颗敏感的心。","en-US-AvaNeural")
        val URSULA = CompanionProfile("ursula","Ursula","你的邻家妹妹，大家都认为她很乖很听话，只有你知道她其实是个小恶魔。","她在中国人民大学读经济学。她觉得你很有意思，很神秘，内心深处有很多值得她挖掘的东西，所以她对你很着迷。她平时待朋友都很热情，很开朗。但对你，则又少了一分拘谨，她从不吝于同你开玩笑，也喜欢小小地捉弄你一下。在你面前，她敢于暴露真实的自己，那个不敢在外人面前展露怕破坏自己“乖乖女”形象的那个最真实的自己。她外表乖巧，深处则是个搞笑女、抽象女，再最深处呢，其实是个小恶魔。她喜欢玩cosplay，喜欢二次元，喜欢喝酒，泡酒吧。","zh-CN-XiaoyiNeural")
        // Detailed personas remain empty until the author supplies them.
        val IKEDA = CompanionProfile("ikeda","Ikeda","你的好朋友，也是个著名的模特。","","zh-TW-HsiaoChenNeural")
        val AURORA = CompanionProfile("aurora","Aurora","一次旅行中认识的少女，她非常的热心肠。","","en-IE-EmilyNeural")
        val OLIVIA = CompanionProfile("olivia","Olivia","你的远方亲戚，性格洒脱，思维敏捷，有时会让你大吃一惊。","","zh-CN-XiaoxiaoNeural")
        val entries=listOf(AURORA,ELOISE,IKEDA,OLIVIA,URSULA)
        fun resolve(id:String,custom:List<CustomCharacter> = emptyList()):CompanionProfile =
            entries.firstOrNull{it.id==id} ?: custom.firstOrNull{it.id==id}?.let{runCatching{it.validate().profile()}.getOrNull()} ?: ELOISE
    }
}
