package com.eloise.app.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.MessageActionButton

@Composable
internal fun SpeechTranscriptDialog(id:String,title:String,initial:String,original:String,note:String,requireChange:Boolean,
    error:String?=null,onCancel:()->Unit,onSend:(String)->Unit) {
    var text by rememberSaveable(id){mutableStateOf(initial)}
    AlertDialog(onDismissRequest=onCancel,modifier=Modifier.testTag("speech-transcript-dialog"),title={Text(title)},text={
        Column(Modifier.heightIn(max=340.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(note,style=MaterialTheme.typography.bodySmall)
            error?.let{Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
            OutlinedTextField(value=text,onValueChange={if(it.length<=4000)text=it},label={Text("实际说的话")},minLines=2,maxLines=6,
                modifier=Modifier.fillMaxWidth().testTag("speech-transcript-text"))
            if(original!=text)Text("原始识别：$original",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={MessageActionButton(enabled=text.isNotBlank() && text.length<=4000 && (!requireChange || text.trim()!=initial.trim()),
        onClick={onSend(text.trim())},modifier=Modifier.testTag("speech-transcript-send")){Text(if(requireChange)"修订并回复"else "发送")}},
        dismissButton={MessageActionButton(onClick=onCancel,modifier=Modifier.testTag("speech-transcript-cancel")){Text("取消")}})
}
