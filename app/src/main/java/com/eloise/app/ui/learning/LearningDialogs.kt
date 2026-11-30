package com.eloise.app.ui.learning

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.eloise.app.core.learning.LearningRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SaveWordDialog(repository: LearningRepository, source: String, sessionId: String,
                   initialWord: String = "", initialMeaning: String = "", onDismiss: () -> Unit) {
    var input by remember { mutableStateOf(initialWord) }
    var meaning by remember { mutableStateOf(initialMeaning) }
    var resolvedInput by remember { mutableStateOf<String?>(null) }
    var choices by remember { mutableStateOf(emptyList<String>()) }
    var lemma by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val contentHeight=(LocalConfiguration.current.screenHeightDp.dp * .5f).coerceAtMost(360.dp)
    LaunchedEffect(input) {
        choices = if(initialWord.isNotBlank()) listOf(initialWord) else repository.lemmas(input)
        lemma = choices.firstOrNull().orEmpty()
        resolvedInput = input
    }
    AlertDialog(modifier=Modifier.navigationBarsPadding(),onDismissRequest = { if(!busy) onDismiss() }, title={ Text("加入单词本") }, text={
        Column(Modifier.heightIn(max=contentHeight).verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(source.isNotBlank()) {
                Text("从这句话选择单词", style=MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Regex("[A-Za-z]+(?:['-][A-Za-z]+)*").findAll(source).map { it.value.lowercase() }.distinct().take(18).forEach { token ->
                        AssistChip(onClick={input=token},label={Text(token)})
                    }
                }
            }
            OutlinedTextField(input,{input=it}, label={Text("英文单词")}, enabled=!busy && initialWord.isBlank(), singleLine=true)
            if(choices.isNotEmpty()) {
                Text("WordNet 词元（有歧义时请选择）", style=MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    choices.forEach { candidate -> FilterChip(selected=lemma==candidate,onClick={lemma=candidate},label={Text(candidate)}) }
                }
            }
            OutlinedTextField(meaning,{meaning=it},label={Text("中文释义（可选）")},enabled=!busy)
            Text("收藏记为见过/听过；复习和开口记录分别保存。", style=MaterialTheme.typography.bodySmall)
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }
    },confirmButton={ TextButton(enabled=!busy && resolvedInput == input && lemma.isNotBlank(),onClick={
        busy=true
        scope.launch { try { repository.saveWord(lemma,meaning,source,sessionId); onDismiss() }
            catch(c:CancellationException){throw c} catch(e:Exception){error=e.message} finally {busy=false} }
    }) {Text(if(busy) "正在保存…" else "保存单词")} },dismissButton={TextButton(onClick=onDismiss,enabled=!busy){Text("取消")}})
}
