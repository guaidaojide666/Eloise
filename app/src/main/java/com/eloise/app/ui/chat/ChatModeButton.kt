package com.eloise.app.ui.chat

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.eloise.app.ui.theme.GlassDropdownMenu
import com.eloise.app.ui.theme.GlassPanel

/** Long press is help only; it must never also toggle the mode. */
@Composable
fun ChatModeButton(tag:String,label:String,icon:ImageVector,checked:Boolean,enabled:Boolean=true,description:String,onToggle:()->Unit) {
    var help by remember{mutableStateOf(false)}
    Box {
        Box(Modifier.size(48.dp).testTag(tag).combinedClickable(
            onClick={if(enabled)onToggle()},onLongClick={help=true},onLongClickLabel="查看${label}说明",role=Role.Switch)
            .semantics {
                contentDescription=label;toggleableState=ToggleableState(checked);stateDescription=if(checked)"已开启" else "已关闭"
                if(!enabled)disabled()
            },contentAlignment=Alignment.Center) {
            GlassPanel(Modifier.size(44.dp),radius=22,tint=if(checked)MaterialTheme.colorScheme.onSurface.copy(alpha=.16f)else Color.White.copy(alpha=.06f)) {
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Icon(icon,null,tint=MaterialTheme.colorScheme.onSurface.copy(alpha=if(enabled)1f else .45f))}
            }
        }
        GlassDropdownMenu(help,{help=false},modifier=Modifier.widthIn(max=280.dp).testTag("$tag-help")) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(label,style=MaterialTheme.typography.titleMedium)
                Text(description,style=MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
