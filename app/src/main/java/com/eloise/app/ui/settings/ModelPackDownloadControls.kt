package com.eloise.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.eloise.app.core.provider.*
import com.eloise.app.ui.theme.GlassButton as Button

@Composable
fun ModelPackDownloadControls(spec:ModelPackSpec,state:ModelPackState,onDownload:()->Unit,onPause:()->Unit) {
    Text(when(state){
        ModelPackState.Unavailable->"暂未开放下载"
        ModelPackState.NotInstalled->"未安装 · 约 ${spec.estimatedSizeMb} MB"
        is ModelPackState.Downloading->"下载中 ${(state.progressFraction*100).toInt()}%"+if(state.attempt>1)" · 正在重试 ${state.attempt}/3" else ""
        ModelPackState.Verifying->"正在校验并安装…"
        is ModelPackState.Ready->"文件已安装 · v${state.version}"
        is ModelPackState.Failed->state.errorMessage
    },style=MaterialTheme.typography.labelMedium,modifier=Modifier.testTag("pack-status-${spec.id}"))
    when(state) {
        is ModelPackState.Downloading->{
            LinearProgressIndicator(progress={state.progressFraction},modifier=Modifier.fillMaxWidth())
            TextButton(onClick=onPause,modifier=Modifier.testTag("pack-pause-${spec.id}")){Text("暂停下载")}
        }
        is ModelPackState.Failed,ModelPackState.NotInstalled->Button(onClick=onDownload,modifier=Modifier.testTag("pack-download-${spec.id}")){
            Text(if(state is ModelPackState.Failed){if(state.resumableBytes>0)"继续下载" else "重试下载"}else "下载安装")
        }
        else->Unit
    }
}
