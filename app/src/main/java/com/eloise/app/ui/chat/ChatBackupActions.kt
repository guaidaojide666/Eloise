package com.eloise.app.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.eloise.app.core.pipeline.VoiceConversationCoordinator
import com.eloise.app.core.storage.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

class ChatBackupActions(val busy:Boolean,val export:()->Unit,val import:()->Unit)

/** Kept outside the dropdown lifetime so the document picker can safely return after it closes. */
@Composable
fun rememberChatBackupActions(repository:ChatBackupRepository,conversation:VoiceConversationCoordinator,enabled:Boolean):ChatBackupActions {
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    val latestEnabled by rememberUpdatedState(enabled)
    var busy by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf<Pair<PreparedChatBackup,SavedChatSession>?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    val latestPreview by rememberUpdatedState(preview)
    DisposableEffect(repository,conversation){onDispose{latestPreview?.first?.close()}}
    fun perform(block:suspend()->Unit){scope.launch {
        busy=true
        try{check(latestEnabled){"请先结束当前语音或评分"};block()}
        catch(c:CancellationException){throw c}
        catch(_:Exception){preview?.first?.close();preview=null;notice="聊天备份未完成，请检查文件、存储空间或当前聊天是否已变化后重新选择文件。"}
        finally{busy=false}
    }}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null)perform {
            val snapshot=conversation.snapshotForBackup()
            withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use{repository.export(snapshot,it)}}
            notice="聊天备份已导出"
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)perform {
            var prepared:PreparedChatBackup?=null
            try {
                withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openInputStream(uri)).use{repository.prepare(it)}.also{prepared=it}}
                val expected=conversation.snapshotForBackup(allowFailedRestore=true)
                preview?.first?.close();preview=checkNotNull(prepared) to expected;prepared=null
            }finally{prepared?.close()}
        }
    }
    preview?.let{(prepared,expected)->AlertDialog(onDismissRequest={if(!busy){preview=null;prepared.close()}},
        title={Text("替换当前聊天？")},text={Column {
            Text("${prepared.messageCount} 条消息 · ${prepared.recordingCount} 段原声")
            Text("确认后替换当前聊天。学习记录、角色和连接设置保留。")
            if(prepared.missingRecordings>0)Text("${prepared.missingRecordings} 条消息缺少原声，文字和已有评分会保留。")
            if(busy)LinearProgressIndicator()
        }},confirmButton={TextButton(enabled=!busy && enabled,onClick={perform {
            repository.restore(prepared){incoming->conversation.replaceFromBackup(expected,incoming)}
            preview=null;prepared.close();notice="当前聊天已恢复"
        }}){Text("替换当前聊天")}},dismissButton={TextButton(enabled=!busy,onClick={preview=null;prepared.close()}){Text("取消")}})}
    notice?.let{message->AlertDialog(onDismissRequest={notice=null},title={Text("聊天备份")},text={Text(message)},
        confirmButton={TextButton(onClick={notice=null}){Text("确定")}})}
    return ChatBackupActions(busy,
        {if(enabled && !busy)export.launch("Eloise-chat-${SimpleDateFormat("yyyyMMdd-HHmm",Locale.US).format(Date())}.zip")},
        {if(enabled && !busy)import.launch(arrayOf("application/zip","application/octet-stream"))})
}
