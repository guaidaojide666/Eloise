package com.eloise.app.ui.scene

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import com.eloise.app.core.character.CompanionProfile
import com.eloise.app.ui.theme.LocalGlassSource
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/** Full-screen overlays own their photo source so their glass samples the visible scene. */
@Composable
fun GlassScene(profile: CompanionProfile, enabled: Boolean, content: @Composable BoxScope.() -> Unit) {
    val haze = rememberHazeState()
    CompositionLocalProvider(LocalGlassSource provides haze, LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Box(Modifier.fillMaxSize()) {
            SceneBackdrop(enabled,Modifier.fillMaxSize().hazeSource(haze),profile=profile)
            content()
        }
    }
}
