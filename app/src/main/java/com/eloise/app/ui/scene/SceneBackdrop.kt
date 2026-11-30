package com.eloise.app.ui.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.eloise.app.R
import com.eloise.app.core.character.CompanionProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private object ScenePhotoCache {
    private val images = object:LruCache<String, Bitmap>(16*1024) {
        override fun sizeOf(key:String,value:Bitmap)=(value.allocationByteCount/1024).coerceAtLeast(1)
    }
    @Synchronized fun load(context:Context,resource:Int?,file:File?,cacheKey:String):Bitmap? {
        images.get(cacheKey)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if(file!=null)BitmapFactory.decodeFile(file.path,bounds) else if(resource!=null)BitmapFactory.decodeResource(context.resources,resource,bounds)
        var sample = 1
        while(bounds.outWidth / sample > 1536 || bounds.outHeight / sample > 2560) sample *= 2
        val options=BitmapFactory.Options().apply{inSampleSize=sample}
        return (if(file!=null)BitmapFactory.decodeFile(file.path,options) else if(resource!=null)BitmapFactory.decodeResource(context.resources,resource,options) else null)
            ?.also{images.put(cacheKey,it)}
    }
}

@Composable
private fun SceneImage(resource:Int?,file:File?,description:String?,modifier:Modifier,alignment:Alignment) {
    val context = LocalContext.current.applicationContext
    val cacheKey=if(file!=null)"${file.path}:${file.lastModified()}:${file.length()}" else "res:$resource"
    key(cacheKey) {
        val bitmap by produceState<Bitmap?>(null, context) {
            value = withContext(Dispatchers.IO) { ScenePhotoCache.load(context,resource,file,cacheKey) }
        }
        bitmap?.let {
            Image(it.asImageBitmap(), contentDescription = description, modifier = modifier,
                alignment = alignment, contentScale = ContentScale.Crop)
        }
    }
}

/** Shared decoded images use a bounded 16 MB cache; no animation clock or audio subscription. */
@Composable
fun ScenePhoto(modifier:Modifier=Modifier,companionId:String="eloise",profile:CompanionProfile=CompanionProfile.resolve(companionId),fileOverride:File?=null) {
    val context=LocalContext.current
    val file=fileOverride ?: profile.backgroundFile?.let{File(context.filesDir,"characters/$it")}
    Box(modifier.testTag("scene-photo")) {
        SceneImage(if(profile.builtIn) {when(profile.id){"ursula"->R.drawable.ursula_photo;"ikeda"->R.drawable.ikeda_photo;"aurora"->R.drawable.aurora_photo;"olivia"->R.drawable.olivia_photo;else->R.drawable.eloise_photo}} else null,file,
            null, Modifier.fillMaxSize().testTag("scene-photo-${profile.id}"), Alignment.TopCenter)
    }
}

@Composable
fun CompanionAvatar(companionId:String,modifier:Modifier=Modifier,profile:CompanionProfile=CompanionProfile.resolve(companionId),fileOverride:File?=null) {
    val context=LocalContext.current
    val file=fileOverride ?: profile.avatarFile?.let{File(context.filesDir,"characters/$it")}
    Box(modifier) {
        SceneImage(if(profile.builtIn){when(profile.id){"ursula"->R.drawable.ursula_avatar;"ikeda"->R.drawable.ikeda_avatar;"aurora"->R.drawable.aurora_avatar;"olivia"->R.drawable.olivia_avatar;else->R.drawable.eloise_avatar}} else null,file,
            "${profile.displayName} 头像", Modifier.fillMaxSize().testTag("companion-avatar-${profile.id}"), Alignment.Center)
    }
}

@Composable
fun SceneBackdrop(enabled: Boolean, modifier: Modifier = Modifier,
    dark:Boolean=MaterialTheme.colorScheme.background.luminance()<.5f,companionId:String="eloise",
    profile:CompanionProfile=CompanionProfile.resolve(companionId),fileOverride:File?=null) {
    val base = if(dark) Color(0xFF202126) else Color(0xFFF8F8F7)
    Box(modifier.background(base).testTag("scene-background")) {
        if(enabled) {
            ScenePhoto(Modifier.fillMaxSize(),companionId,profile,fileOverride)
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha=if(dark).06f else .14f)))
            if(dark)Box(Modifier.fillMaxSize().background(base.copy(alpha=.36f)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                base.copy(alpha=if(profile.builtIn).10f else .60f), Color.Transparent, base.copy(alpha=.55f)))))
        }
    }
}
