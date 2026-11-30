package com.eloise.app.ui.theme

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.hazeGlass

val LocalGlassSource = staticCompositionLocalOf<HazeState?> { null }

/** Shared photo source with diffusion and highlights, without displacing the background image. */
@Composable
fun GlassPanel(modifier: Modifier = Modifier, radius: Int = 28,
    tint: Color = Color.White.copy(alpha=.06f), content: @Composable BoxScope.() -> Unit) {
    Box(modifier.glassMaterial(radius,tint),content=content)
}

@Composable
fun Modifier.glassMaterial(radius: Int = 28, tint: Color = Color.White.copy(alpha=.06f)): Modifier {
    val source = LocalGlassSource.current
    val shape = remember(radius) { RoundedCornerShape(radius.dp) }
    val style = remember(shape,tint) { GlassStyle.clear.then {
        optics(GlassOptics.clear.copy(
            refractionStrength=0f,
            refractionDisplacement=0.dp,
            refractionFoldStrength=0f,
            refractionDetailIntensity=0f
        ))
        shape(shape)
        tint(tint)
        specularIntensity(.45f)
        whitePoint(-.12f)
        chromaMultiplier(.95f)
        chromaticAberrationStrength(0f)
        edgeSoftness(1.dp)
    } }
    // Standalone previews/dialog tests have no scene. Keep a readable tinted fallback there.
    val material=if(source!=null) Modifier.hazeGlass(input=HazeInput.Sources(source),style=style) else Modifier.background(tint)
    return clip(shape).then(material)
        .border(.7.dp,Brush.linearGradient(listOf(Color.White.copy(alpha=.58f),Color.White.copy(alpha=.08f),Color.White.copy(alpha=.28f))),shape)
}
