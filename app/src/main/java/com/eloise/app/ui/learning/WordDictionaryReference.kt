package com.eloise.app.ui.learning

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
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog
import kotlinx.coroutines.CancellationException

@Composable internal fun WordDictionaryReference(container:EloiseAppContainer,word:String,onSourceOpen:()->Unit){
    var retry by remember(word){mutableIntStateOf(0)}
    var expanded by rememberSaveable(word){mutableStateOf(false)}
    var source by remember{mutableStateOf(false)}
    var entry by remember(word){mutableStateOf<DictionaryEntry?>(null)}
    var loading by remember(word){mutableStateOf(true)}
    var failed by remember(word){mutableStateOf(false)}
    LaunchedEffect(container,word,retry){
        loading=true;failed=false
        try{entry=container.wordDictionary.lookup(word)}
        catch(c:CancellationException){throw c}
        catch(_:Exception){failed=true}
        finally{loading=false}
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        if(loading)Text("正在读取词典…",style=MaterialTheme.typography.bodySmall)
        else if(failed){
            Text("词典参考暂不可用，原词书释义保留",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("book-dictionary-error"))
            TextButton(onClick={retry++},modifier=Modifier.testTag("book-dictionary-retry")){Text("重试")}
        }else if(entry==null)Text("离线词典未收录此词",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("book-dictionary-missing"))
        else entry?.let{reference->
            if(reference.phonetic.isNotBlank()){
                Text("参考音标 · ECDICT",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text(reference.phonetic,style=MaterialTheme.typography.bodyLarge,modifier=Modifier.testTag("book-dictionary-phonetic"))
            }
            TextButton(onClick={expanded=!expanded},modifier=Modifier.testTag("book-dictionary-expand")){
                Text(if(expanded)"收起词典释义与词形"else "词典释义与词形")
            }
            if(expanded){
                if(reference.senses.isNotEmpty()){
                    Text("英文释义",style=MaterialTheme.typography.titleSmall)
                    reference.senses.forEachIndexed{i,sense->Text("${i+1}. $sense",style=MaterialTheme.typography.bodyMedium,modifier=Modifier.testTag("book-dictionary-sense-$i"))}
                }
                if(reference.forms.isNotEmpty()){
                    Text("词形变化",style=MaterialTheme.typography.titleSmall)
                    DictionarySource.formLabels.forEach{(key,label)->reference.forms[key]?.let{value->
                        Text("$label · $value",style=MaterialTheme.typography.bodyMedium,modifier=Modifier.testTag("book-dictionary-form-$key"))
                    }}
                }
                if(reference.senses.isEmpty() && reference.forms.isEmpty())Text("此词暂无补充释义或词形",style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={onSourceOpen();source=true},modifier=Modifier.testTag("book-dictionary-source")){Text("ECDICT · 来源与许可")}
            }
        }
    }
    if(source)DictionarySourceDialog(container){source=false}
}

@Composable private fun DictionarySourceDialog(container:EloiseAppContainer,onClose:()->Unit){
    var license by remember{mutableStateOf("正在读取许可…")}
    LaunchedEffect(container){license=container.wordDictionary.license()}
    GlassAlertDialog(onDismissRequest=onClose,title={Text("词典来源")},text={
        Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()).testTag("book-dictionary-source-content"),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("ECDICT · 离线参考",style=MaterialTheme.typography.titleSmall)
            Text("覆盖当前五份参考词表中的 10,681 个不同词。保留原有音标、英文释义与可识别词形；缺失内容不补造，未提供词典例句。音标为来源原文，不保证与当前 TTS 的美音示范逐一对应。",style=MaterialTheme.typography.bodyMedium)
            Text("修订：${DictionarySource.revision}",style=MaterialTheme.typography.bodySmall)
            Text(DictionarySource.url,style=MaterialTheme.typography.bodySmall)
            Text(license,style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("book-dictionary-license"))
        }
    },confirmButton={TextButton(onClick=onClose,modifier=Modifier.testTag("book-dictionary-source-close")){Text("关闭")}})
}
