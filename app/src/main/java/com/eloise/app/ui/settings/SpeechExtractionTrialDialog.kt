package com.eloise.app.ui.settings

import android.media.MediaPlayer
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.audio.WavRecorder
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.MessageActionButton
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

/** A local audio comparison only: no ASR, chat, TTS, scoring or learning writes. */
@Composable
fun SpeechExtractionTrialDialog(container:EloiseAppContainer,onClose:()->Unit) {
    val context=LocalContext.current;val lifecycle=LocalLifecycleOwner.current;val scope=rememberCoroutineScope()
    val root=remember{File(context.cacheDir,"speech-extraction-trial-${UUID.randomUUID()}")}
    val recorder=remember{WavRecorder(root,container.appScope){container.liveConfig.value.noiseReductionEnabled}}
    var recording by remember{mutableStateOf(false)};var processing by remember{mutableStateOf(false)};var starting by remember{mutableStateOf(false)}
    var elapsed by remember{mutableIntStateOf(0)};var result by remember{mutableStateOf<File?>(null)}
    var original by remember{mutableStateOf<File?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    var job by remember{mutableStateOf<Job?>(null)};var player by remember{mutableStateOf<MediaPlayer?>(null)}
    fun stopPlayer(){player?.let{runCatching{it.release()}};player=null}
    fun cleanup(){job?.cancel();stopPlayer();container.appScope.launch(Dispatchers.IO){
        recorder.cancelRecording()
        // Only this dialog's UUID directory; never touch normal conversation recordings.
        root.walkBottomUp().forEach{it.delete()}
    }}
    fun finish(){if(!recording || processing)return
        recording=false;processing=true
        job=scope.launch{
            try {
                val raw=recorder.stopRecording().getOrThrow().wavFile;original=raw
                val started=SystemClock.elapsedRealtime()
                val config=container.liveConfig.value
                check(config.noiseReductionEnabled && config.onlyMyVoice && config.targetSpeechExtraction){"请先开启降噪、只听我与重叠人声提取"}
                container.speechProtection.prepare(raw).use{prepared->
                    check(prepared.file!=raw){"提取没有启用，请检查设置"}
                    result=withContext(Dispatchers.IO){File(root,"extracted.wav").also{prepared.file.copyTo(it,overwrite=true)}}
                }
                notice="处理用时 ${SystemClock.elapsedRealtime()-started} ms，请试听对照。"
            }catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "提取失败，请重试"}
            finally{processing=false}
        }
    }
    fun play(file:File){stopPlayer();notice=null
        val preview=MediaPlayer();player=preview
        try{preview.setDataSource(file.path);preview.setOnCompletionListener{if(player===it){it.release();player=null}}
            preview.setOnErrorListener{p,_,_->if(player===p){p.release();player=null};notice="播放失败，请重试";true}
            preview.setOnPreparedListener{if(player===it)it.start()};preview.prepareAsync()
        }catch(_:Exception){stopPlayer();notice="播放失败，请重试"}
    }
    LaunchedEffect(recording){if(recording){elapsed=0;while(recording && elapsed<15){delay(1000);elapsed++};if(recording)finish()}}
    DisposableEffect(lifecycle){val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP){cleanup();onClose()}}
        lifecycle.lifecycle.addObserver(observer);onDispose{lifecycle.lifecycle.removeObserver(observer);cleanup()}}
    AlertDialog(onDismissRequest={cleanup();onClose()},title={Text("录音对照测试")},text={
        Column(Modifier.testTag("target-trial-dialog"),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("录制 1–15 秒，可让旁人同时讲话。只在手机处理，不识别、不聊天、不评分；关闭后删除测试录音。")
            if(recording)Text("正在录音 · ${elapsed}秒")
            if(starting)Text("正在准备录音…")
            if(processing)Text("正在提取并核对声音…")
            original?.let{file->MessageActionButton(enabled=!recording && !processing,onClick={play(file)},modifier=Modifier.testTag("target-trial-original")){Text("听原声")}}
            result?.let{file->MessageActionButton(enabled=!recording && !processing,onClick={play(file)},modifier=Modifier.testTag("target-trial-extracted")){Text("听提取后")}}
            if(player!=null)MessageActionButton(onClick={stopPlayer()}){Text("停止播放")}
            notice?.let{Text(it,style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("target-trial-notice"))}
        }
    },confirmButton={MessageActionButton(enabled=!starting && !processing && (!recording || elapsed>=1),onClick={
        if(recording)finish()else{
            stopPlayer();notice=null;result=null;original=null;starting=true
            job=scope.launch{try{withContext(Dispatchers.IO){root.walkBottomUp().filter{it.isFile}.forEach{it.delete()}}
                recorder.startRecording("trial",UUID.randomUUID().toString()).getOrThrow();recording=true
            }catch(c:CancellationException){throw c}catch(_:Exception){notice="无法开始录音，请检查麦克风权限"}finally{starting=false}}
        }
    },modifier=Modifier.testTag("target-trial-record")){Text(if(recording)"完成并提取" else "开始录音")}},
        dismissButton={MessageActionButton(onClick={cleanup();onClose()}){Text("关闭")}})
}
