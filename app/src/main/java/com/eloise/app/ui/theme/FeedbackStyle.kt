package com.eloise.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

enum class FeedbackTone { INFO, POSITIVE, CAUTION, ALTERNATIVE }
@Composable fun feedbackColor(tone:FeedbackTone):Color {
    val dark=MaterialTheme.colorScheme.background.luminance()<.5f
    return when(tone) {
        FeedbackTone.INFO->if(dark)Color(0xFF9DC7FF)else Color(0xFF254F83)
        FeedbackTone.POSITIVE->if(dark)Color(0xFF8ED8CD)else Color(0xFF16645C)
        FeedbackTone.CAUTION->if(dark)Color(0xFFFFD292)else Color(0xFF86500E)
        FeedbackTone.ALTERNATIVE->if(dark)Color(0xFFD0BAF2)else Color(0xFF68428B)
    }
}
@Composable fun scoreColor(score:Int)=feedbackColor(if(score>=80)FeedbackTone.POSITIVE else if(score>=60)FeedbackTone.CAUTION else FeedbackTone.ALTERNATIVE)

/** Visible affordance on photos in both themes; labels stay explicit, without color-only meaning. */
@Composable fun MessageActionButton(onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
    content:@Composable RowScope.()->Unit) {
    val color=feedbackColor(FeedbackTone.INFO)
    OutlinedButton(onClick=onClick,modifier=modifier.heightIn(min=40.dp),enabled=enabled,shape=RoundedCornerShape(14.dp),
        border=BorderStroke(1.dp,color.copy(alpha=if(enabled).50f else .20f)),
        colors=ButtonDefaults.outlinedButtonColors(containerColor=MaterialTheme.colorScheme.surface.copy(alpha=.48f),
            contentColor=color,disabledContainerColor=MaterialTheme.colorScheme.surface.copy(alpha=.22f)),
        contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp),content=content)
}
