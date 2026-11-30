package com.eloise.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.model.UserProfile
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.MessageActionButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun UserProfileSettings(container:EloiseAppContainer) {
    val saved by remember(container){container.settingsStore.state.map{it.effectiveUserProfile()}}.collectAsState(initial=null)
    val scope=rememberCoroutineScope()
    var editing by rememberSaveable{mutableStateOf(false)}
    var original by rememberSaveable{mutableStateOf("")}
    var name by rememberSaveable{mutableStateOf("")}
    var introduction by rememberSaveable{mutableStateOf("")}
    var interests by rememberSaveable{mutableStateOf("")}
    var confirmClear by rememberSaveable{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    fun save(value:UserProfile) {scope.launch{
        busy=true;error=null
        try {
            container.settingsStore.setUserProfile(value,EloiseJson.instance.decodeFromString<UserProfile>(original))
            editing=false;confirmClear=false
        }catch(c:CancellationException){throw c}
        catch(e:Exception){error=e.message ?: "个人资料保存失败，请重试";confirmClear=false}
        finally{busy=false}
    }}
    Card(Modifier.fillMaxWidth().testTag("user-profile-card")) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("个人资料",style=MaterialTheme.typography.titleMedium)
            Text(saved?.preferredName?.ifBlank{"未填写称呼"} ?: "正在读取…",modifier=Modifier.testTag("user-profile-summary"))
            Text("各角色共用。聊天和通话时会随请求发送给已配置的对话服务。",style=MaterialTheme.typography.bodySmall)
            MessageActionButton(enabled=saved!=null,onClick={saved?.let{
                original=EloiseJson.instance.encodeToString(it);name=it.preferredName;introduction=it.introduction;interests=it.interests
                error=null;editing=true
            }},modifier=Modifier.testTag("user-profile-open")){Text("编辑资料")}
        }
    }
    if(editing)AlertDialog(onDismissRequest={if(!busy){editing=false;confirmClear=false}},
        modifier=Modifier.testTag("user-profile-editor"),title={Text("个人资料")},text={
            Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name,{name=it.take(UserProfile.NAME_LIMIT)},label={Text("希望怎么称呼你")},singleLine=true,
                    enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("user-profile-name"))
                OutlinedTextField(introduction,{introduction=it.take(UserProfile.INTRODUCTION_LIMIT)},label={Text("自我介绍")},minLines=2,maxLines=4,
                    supportingText={Text("${introduction.length} / ${UserProfile.INTRODUCTION_LIMIT}")},enabled=!busy,
                    modifier=Modifier.fillMaxWidth().testTag("user-profile-introduction"))
                OutlinedTextField(interests,{interests=it.take(UserProfile.INTERESTS_LIMIT)},label={Text("兴趣爱好")},minLines=2,maxLines=3,
                    supportingText={Text("${interests.length} / ${UserProfile.INTERESTS_LIMIT}")},enabled=!busy,
                    modifier=Modifier.fillMaxWidth().testTag("user-profile-interests"))
                MessageActionButton(enabled=!busy,onClick={confirmClear=true},modifier=Modifier.testTag("user-profile-clear")){Text("清空资料")}
                error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },confirmButton={MessageActionButton(enabled=!busy,onClick={save(UserProfile(name,introduction,interests))},modifier=Modifier.testTag("user-profile-save")){Text("保存")}},
        dismissButton={MessageActionButton(enabled=!busy,onClick={editing=false;confirmClear=false},modifier=Modifier.testTag("user-profile-cancel")){Text("取消")}})
    if(editing && confirmClear)AlertDialog(onDismissRequest={if(!busy)confirmClear=false},title={Text("清空个人资料？")},
        text={Text("后续聊天不再附带这些资料。已发送的聊天和各角色的长期记忆保留。")},
        confirmButton={MessageActionButton(enabled=!busy,onClick={save(UserProfile())},modifier=Modifier.testTag("user-profile-clear-confirm")){Text("清空")}},
        dismissButton={MessageActionButton(enabled=!busy,onClick={confirmClear=false},modifier=Modifier.testTag("user-profile-clear-cancel")){Text("取消")}})
}
