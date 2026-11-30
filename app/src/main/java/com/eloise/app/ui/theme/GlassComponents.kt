package com.eloise.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** App surfaces share the same non-refractive photo material, including popup windows. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, colors: CardColors = CardDefaults.cardColors(),
    onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val tint = colors.containerColor.copy(alpha=.38f)
    GlassPanel(modifier.fillMaxWidth().then(if(onClick!=null) Modifier.clickable(role=Role.Button,onClick=onClick) else Modifier),tint=tint) {
        Column(content=content)
    }
}

@Composable
fun GlassAlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier, dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null, title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null) {
    AlertDialog(onDismissRequest=onDismissRequest,confirmButton=confirmButton,dismissButton=dismissButton,
        icon=icon,title=title,text=text,modifier=modifier.glassMaterial(28,MaterialTheme.colorScheme.surface.copy(alpha=.68f)),
        containerColor=Color.Transparent,tonalElevation=0.dp,
        titleContentColor=MaterialTheme.colorScheme.onSurface,textContentColor=MaterialTheme.colorScheme.onSurface)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassTopAppBar(title: @Composable () -> Unit, modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {},
    colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors()) {
    TopAppBar(title=title,modifier=modifier.statusBarsPadding().padding(horizontal=16.dp,vertical=6.dp)
        .glassMaterial(28,MaterialTheme.colorScheme.surface.copy(alpha=.18f)),windowInsets=WindowInsets(0,0,0,0),
        navigationIcon=navigationIcon,actions=actions,
        colors=colors.copy(containerColor=Color.Transparent,scrolledContainerColor=Color.Transparent))
}

@Composable
fun GlassDropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(expanded=expanded,onDismissRequest=onDismissRequest,
        modifier=modifier.glassMaterial(24,MaterialTheme.colorScheme.surface.copy(alpha=.60f)),
        containerColor=Color.Transparent,tonalElevation=0.dp,shadowElevation=0.dp,shape=RoundedCornerShape(24.dp),content=content)
}

@Composable
fun GlassButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit) {
    Button(onClick=onClick,modifier=modifier.glassMaterial(28,MaterialTheme.colorScheme.surface.copy(alpha=.30f)),
        enabled=enabled,colors=ButtonDefaults.buttonColors(containerColor=Color.Transparent,
            contentColor=MaterialTheme.colorScheme.onSurface,disabledContainerColor=Color.Transparent),
        elevation=null,content=content)
}

@Composable
fun GlassFilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
    FilterChip(selected=selected,onClick=onClick,label=label,enabled=enabled,
        modifier=modifier.glassMaterial(12,MaterialTheme.colorScheme.surface.copy(alpha=if(selected).40f else .12f)),
        colors=FilterChipDefaults.filterChipColors(containerColor=Color.Transparent,selectedContainerColor=Color.Transparent,
            disabledContainerColor=Color.Transparent,disabledSelectedContainerColor=Color.Transparent),border=null)
}

@Composable
fun GlassIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(), content: @Composable () -> Unit) {
    FilledIconButton(onClick=onClick,modifier=modifier.glassMaterial(100,colors.containerColor.copy(alpha=.32f)),enabled=enabled,
        colors=colors.copy(containerColor=Color.Transparent,disabledContainerColor=Color.Transparent),content=content)
}

@Composable
fun GlassSurface(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surface,
    shape: Shape = MaterialTheme.shapes.extraLarge, border: BorderStroke? = null,
    onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Surface(modifier=modifier.glassMaterial(24,color.copy(alpha=.40f))
        .then(if(onClick!=null) Modifier.clickable(role=Role.Button,onClick=onClick) else Modifier),
        color=Color.Transparent,shape=shape,border=border,content=content)
}
