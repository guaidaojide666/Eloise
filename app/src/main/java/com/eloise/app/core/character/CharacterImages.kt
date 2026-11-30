package com.eloise.app.core.character

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import androidx.core.graphics.scale
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

object CharacterImages {
    const val MAX_BYTES = 8 * 1024 * 1024
    fun read(input:InputStream,max:Int=MAX_BYTES):ByteArray {
        val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
        while(true) {val n=input.read(buffer);if(n<0)break
            require(out.size().toLong()+n<=max){"文件过大，请选择较小的文件"};out.write(buffer,0,n)}
        return out.toByteArray()
    }
    fun normalize(bytes:ByteArray,avatar:Boolean):ByteArray {
        require(bytes.size<=MAX_BYTES){"图片超过 8 MB"}
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outWidth>0 && bounds.outHeight>0 && bounds.outWidth.toLong()*bounds.outHeight<=100_000_000){"图片无效或分辨率过大"}
        val limit=if(avatar)512 else 2048;var sample=1
        while(maxOf(bounds.outWidth,bounds.outHeight)/sample>limit)sample*=2
        val original=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inSampleSize=sample})){"无法读取图片"}
        var current=original
        try {
            val orientation=runCatching{ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)}.getOrDefault(1)
            val matrix=Matrix().apply {when(orientation) {
                2->setScale(-1f,1f);3->setRotate(180f);4->setScale(1f,-1f)
                5->{setRotate(90f);postScale(-1f,1f)};6->setRotate(90f)
                7->{setRotate(-90f);postScale(-1f,1f)};8->setRotate(-90f)}}
            if(orientation in 2..8)current=Bitmap.createBitmap(original,0,0,original.width,original.height,matrix,true)
            val scale=minOf(1f,limit.toFloat()/maxOf(current.width,current.height))
            val sized=if(scale<1)current.scale((current.width*scale).toInt().coerceAtLeast(1),(current.height*scale).toInt().coerceAtLeast(1),true) else current
            try{
                val flat=if(sized.hasAlpha())Bitmap.createBitmap(sized.width,sized.height,Bitmap.Config.ARGB_8888).also{bitmap->
                    android.graphics.Canvas(bitmap).apply{drawColor(android.graphics.Color.WHITE);drawBitmap(sized,0f,0f,null)}
                } else sized
                try{return ByteArrayOutputStream().also{check(flat.compress(Bitmap.CompressFormat.JPEG,92,it))}.toByteArray()}
                finally{if(flat!==sized)flat.recycle()}
            }
            finally{if(sized!==current)sized.recycle()}
        }finally{if(current!==original)current.recycle();original.recycle()}
    }
}
