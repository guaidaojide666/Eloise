package com.eloise.app.ui.learning

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.eloise.app.core.storage.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

@Composable
fun LearningBackupControls(manager: BackupManager,menuOpen:Boolean?=null,onMenuDismiss:()->Unit={}) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var menu by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf<Pair<String,LearningBackupPayload>?>(null)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    fun perform(block:suspend()->Unit) { scope.launch {
        busy=true
        try{block()}catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception){notice=error.message ?: "备份操作失败，请重试"}finally{busy=false}
    } }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        if(uri!=null) perform { withContext(Dispatchers.IO) {
            val json=manager.exportBackupJson()
            val bytes=json.toByteArray(Charsets.UTF_8)
            require(bytes.size<=LearningBackupFiles.MAX_BYTES){"备份超过 10 MB，当前版本无法导出此大小的学习备份"}
            requireNotNull(context.contentResolver.openOutputStream(uri,"wt")){"无法打开导出文件"}.use{
                it.write(bytes);it.flush()
            }
        };notice="学习备份已导出" }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null) perform {
            preview=withContext(Dispatchers.IO) {
                val raw=requireNotNull(context.contentResolver.openInputStream(uri)){"无法读取备份文件"}.use{LearningBackupFiles.read(it)}
                raw to manager.validate(raw)
            }
        }
    }
    Column {
        if(menuOpen==null)TextButton(enabled=!busy,onClick={menu=true}){Text(if(busy)"处理中…" else "备份",style=MaterialTheme.typography.labelMedium)}
        DropdownMenu(expanded=menuOpen ?: menu,onDismissRequest={menu=false;onMenuDismiss()}) {
            DropdownMenuItem(text={Text("导出学习备份")},onClick={
                menu=false;onMenuDismiss();export.launch("Eloise-learning-${SimpleDateFormat("yyyyMMdd-HHmm",Locale.US).format(Date())}.json")
            })
            DropdownMenuItem(text={Text("导入学习备份")},onClick={menu=false;onMenuDismiss();import.launch(arrayOf("application/json","text/plain","application/octet-stream"))})
        }
    }
    preview?.let{(raw,payload)->BackupPreviewDialog(payload,busy,onCancel={preview=null},onConfirm={perform {
        withContext(Dispatchers.IO){manager.validateAndRestore(raw).getOrThrow()}
        preview=null;notice="学习备份已恢复"
    }})}
    notice?.let{message->AlertDialog(onDismissRequest={notice=null},title={Text("学习备份")},
        text={Text(message)},confirmButton={TextButton(onClick={notice=null}){Text("确定")}})}
}

@Composable
fun BackupPreviewDialog(payload:LearningBackupPayload,busy:Boolean,onCancel:()->Unit,onConfirm:()->Unit) {
    AlertDialog(onDismissRequest={if(!busy)onCancel()},title={Text("替换学习记录？")},text={Column{
        Text("文件校验通过：${payload.words.size} 个单词、${payload.favoriteSentences.size} 个收藏句、${payload.sentencePractices.size} 条收藏句开口记录、${payload.evidenceLogs.size} 条使用证据、${payload.reviews.size} 条复习记录、${payload.lessonReports.size} 份课程结算、${payload.memories.size} 条记忆。")
        Text("确认后会覆盖当前学习数据。供应商设置和 API Key 不受影响。")
        if(busy)LinearProgressIndicator()
    }},confirmButton={TextButton(enabled=!busy,onClick=onConfirm){Text("替换学习数据")}},
        dismissButton={TextButton(enabled=!busy,onClick=onCancel){Text("取消")}})
}
