package com.eloise.app.ui.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.ui.theme.GlassAlertDialog
import com.eloise.app.ui.theme.MessageActionButton

@Composable internal fun WordbookBatchRemoveDialog(name:String,words:List<String>,busy:Boolean,onDismiss:()->Unit,onConfirm:()->Unit){
    GlassAlertDialog(onDismissRequest=onDismiss,title={Text("移出 ${words.size} 词？")},text={
        Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("仅从“$name”移出以下词条。收藏、已有学习记录与其他词书保留。")
            Text(words.joinToString(" · "),Modifier.testTag("book-selection-preview"),style=MaterialTheme.typography.bodyMedium)
        }
    },confirmButton={MessageActionButton(enabled=!busy,onClick=onConfirm,modifier=Modifier.testTag("book-selection-confirm")){Text("移出词表")}},
        dismissButton={TextButton(enabled=!busy,onClick=onDismiss,modifier=Modifier.testTag("book-selection-cancel")){Text("取消")}})
}
