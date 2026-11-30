package com.eloise.app.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun MessageMeaningDialog(service:MessageMeaningService,sessionKey:String,target:MessageMeaningTarget,onDismiss:()->Unit) {
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current
    var result by remember(sessionKey,target){mutableStateOf<MessageMeaning?>(null)}
    var busy by remember(sessionKey,target){mutableStateOf(true)}
    var error by remember(sessionKey,target){mutableStateOf<String?>(null)}
    suspend fun fetch(refresh:Boolean=false) {
        busy=true;error=null;result=null
        try{result=service.fetch(sessionKey,target,refresh)}
        catch(c:CancellationException){throw c}
        catch(_:MessageMeaningTimeout){error="释义请求超时，请重试"}
        catch(_:MessageMeaningInvalidResult){error="释义结果不完整，请重试"}
        catch(_:Exception){error="暂时无法获取释义，请检查连接设置后重试"}
        finally{busy=false}
    }
    LaunchedEffect(sessionKey,target){fetch()}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)onDismiss()}
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer)}
    }
    val bounds=LocalWindowInfo.current.containerSize
    val height=(with(LocalDensity.current){bounds.height.toDp()}*.5f).coerceAtMost(400.dp)
    AlertDialog(onDismissRequest=onDismiss,modifier=Modifier.navigationBarsPadding().testTag("message-meaning-dialog"),title={Text("中文释义")},text={
        Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(busy){LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在获取…",Modifier.testTag("meaning-loading"))}
            result?.let{Text(it.translationZh,Modifier.testTag("meaning-result"));Text("AI 释义",style=MaterialTheme.typography.labelSmall)}
            error?.let{Text(it,Modifier.testTag("meaning-error"),color=MaterialTheme.colorScheme.error)}
        }
    },confirmButton={TextButton(onClick=onDismiss,modifier=Modifier.testTag("meaning-close")){Text("关闭")}},
        dismissButton={if(!busy)TextButton(onClick={scope.launch{fetch(refresh=true)}},modifier=Modifier.testTag("meaning-retry")){Text(if(error!=null)"重试" else "重新获取")}})
}
