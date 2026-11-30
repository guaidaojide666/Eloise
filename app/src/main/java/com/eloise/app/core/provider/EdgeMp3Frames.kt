package com.eloise.app.core.provider

import java.io.IOException

/** Incremental MPEG-2 Layer III framing for Edge's requested mono 24 kHz output.
 * Frame size: 72 * bitrate / sample rate; each frame represents 576 samples.
 * See Android's MpegAudioUtil / MP3Extractor. No decoder implementation is bundled here.
 */
internal class EdgeMp3Frames {
    private var pending=byteArrayOf()
    private var beginning=true
    private var frames=0
    fun append(bytes:ByteArray):List<ByteArray> {
        require(bytes.size<=256*1024){"语音音频块过大"}
        pending+=bytes
        var offset=0
        val result=mutableListOf<ByteArray>()
        if(beginning) {
            if(pending.size<3)return result
            if(pending[0]==73.toByte() && pending[1]==68.toByte() && pending[2]==51.toByte()) {
                if(pending.size<10)return result
                val version=pending[3].toInt() and 255
                require(version in 2..4 && (6..9).all{pending[it].toInt() and 128==0}){"语音 ID3 头无效"}
                val size=(6..9).fold(0){sum,index->(sum shl 7)+(pending[index].toInt() and 127)}
                val end=10+size+if(version==4 && pending[5].toInt() and 16!=0)10 else 0
                require(end<=64*1024){"语音 ID3 头过大"}
                if(pending.size<end)return result
                offset=end
            }
            beginning=false
        }
        while(pending.size-offset>=4) {
            val a=pending[offset].toInt() and 255;val b=pending[offset+1].toInt() and 255
            val c=pending[offset+2].toInt() and 255;val d=pending[offset+3].toInt() and 255
            if(a!=255 || b and 224!=224 || (b shr 3) and 3!=2 || (b shr 1) and 3!=1 ||
                (c shr 2) and 3!=1 || (d shr 6)!=3)throw IOException("角色语音不是支持的 24 kHz 单声道 MP3")
            val rate=(c shr 4) and 15
            if(rate !in 1..14)throw IOException("角色语音 MP3 帧无效")
            val size=72_000*BITRATES[rate]/24_000+((c shr 1) and 1)
            if(pending.size-offset<size)break
            result+=pending.copyOfRange(offset,offset+size);frames++;offset+=size
        }
        pending=pending.copyOfRange(offset,pending.size)
        return result
    }
    fun finish(){if(pending.isNotEmpty() || frames==0)throw IOException("角色语音 MP3 未完整结束")}
    private companion object { val BITRATES=intArrayOf(0,8,16,24,32,40,48,56,64,80,96,112,128,144,160,0) }
}
