/* Kotlin adaptation of edge-tts 7.3.1 drm.py.
 * Copyright 2025 rany <rany@riseup.net>. SPDX-License-Identifier: LGPL-3.0-only
 * Original and corresponding source: third_party/edge_tts/.
 */
package com.eloise.app.core.provider

import java.nio.ByteBuffer
import java.nio.ByteOrder

object EdgeToken {
    const val CLIENT_TOKEN="6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val MASK=0xffffffffL
    private val initial=longArrayOf(0x6a09e667L,0xbb67ae85L,0x3c6ef372L,0xa54ff53aL,0x510e527fL,0x9b05688cL,0x1f83d9abL,0x5be0cd19L)
    private val initialState=longArrayOf(0xfd9fbea2L,0x91243ce7L,0xbe499094L,0xcd2e1e0aL,0x6c006f49L,0x04bd35abL,0xfeb0a7e4L,0x03effbd2L)
    private val schedule=longArrayOf(0xeb24bf9eL,0x1558691fL,0xa0c09ee2L,0x0cfa32baL,0xa622ee8cL,0xd1dd9491L,0xc0dd25a0L,0xf9e70ab6L,0xf0c31573L,0x7058ce4eL,0x7188e606L,0x00e5ab33L,0xd258b060L,0x72766564L)
    private val constants=longArrayOf(0x428a2f98L,0x71374491L,0xb5c0fbcfL,0xe9b5dba5L,0x3956c25bL,0x59f111f1L,0x923f82a4L,0xab1c5ed5L,0xd807aa98L,0x12835b01L,0x243185beL,0x550c7dc3L,0x72be5d74L,0x80deb1feL,0x9bdc06a7L,0xc19bf174L,0xe49b69c1L,0xefbe4786L,0x0fc19dc6L,0x240ca1ccL,0x2de92c6fL,0x4a7484aaL,0x5cb0a9dcL,0x76f988daL,0x983e5152L,0xa831c66dL,0xb00327c8L,0xbf597fc7L,0xc6e00bf3L,0xd5a79147L,0x06ca6351L,0x14292967L,0x27b70a85L,0x2e1b2138L,0x4d2c6dfcL,0x53380d13L,0x650a7354L,0x766a0abbL,0x81c2c92eL,0x92722c85L,0xa2bfe8a1L,0xa81a664bL,0xc24b8b70L,0xc76c51a3L,0xd192e819L,0xd6990624L,0xf40e3585L,0x106aa070L,0x19a4c116L,0x1e376c08L,0x2748774cL,0x34b0bcb5L,0x391c0cb3L,0x4ed8aa4aL,0x5b9cca4fL,0x682e6ff3L,0x748f82eeL,0x78a5636fL,0x84c87814L,0x8cc70208L,0x90befffaL,0xa4506cebL,0xbef9a3f7L,0xc67178f2L)
    private val coefficients=longArrayOf(0xe82e91b1L,0x44de24c6L,0x3beb65bcL,0xc89c5933L,0x8d1ec211L,0x314ef5d5L,0xe92491b1L,0xf0a5b9d5L,0x06064cf3L,0xda79fa60L,0xbed20560L,0x89f9c9f8L,0x35fa38c6L,0xcb49e3c6L)
    private val offsets=longArrayOf(0xb32700d0L,0x88dff51dL,0x29514038L,0xb328cbdfL,0xd405b4d5L,0x26e55f3cL,0x607801c6L,0x82b2c1fbL,0xfa51a3daL,0x207cc464L,0x3c3c74f3L,0xd2d14b61L,0xbb04a2c1L,0xc5626167L)
    private fun rol(x:Long)=((x shl 16) or (x ushr 16)) and MASK
    private fun ror(x:Long,n:Int)=((x ushr n) or (x shl (32-n))) and MASK
    private fun sigma0(x:Long)=ror(x,7) xor ror(x,18) xor (x ushr 3)
    private fun sigma1(x:Long)=ror(x,17) xor ror(x,19) xor (x ushr 10)
    private fun expand(w:LongArray,start:Int){for(i in start..63)w[i]=(sigma1(w[i-2])+w[i-7]+sigma0(w[i-15])+w[i-16]) and MASK}
    private fun rounds(s:LongArray,w:LongArray,start:Int):LongArray {
        var a=s[0];var b=s[1];var c=s[2];var d=s[3];var e=s[4];var f=s[5];var g=s[6];var h=s[7]
        for(i in start..63){
            val k=if(start==14 && i==14)0xc9dc06a7L else constants[i]
            val t1=h+(ror(e,6) xor ror(e,11) xor ror(e,25))+(g xor (e and (f xor g)))+k+w[i]
            val t2=(ror(a,2) xor ror(a,13) xor ror(a,22))+((a and b) or (c and (a or b)))
            h=g;g=f;f=e;e=(d+t1) and MASK;d=c;c=b;b=a;a=(t1+t2) and MASK
        }
        return longArrayOf(a,b,c,d,e,f,g,h)
    }
    private fun add(a:LongArray,b:LongArray)=LongArray(8){(a[it]+b[it]) and MASK}
    private fun big(bytes:ByteArray,start:Int,count:Int):Long {var n=0L;for(i in start until start+count)n=(n shl 8) or (bytes[i].toLong() and 255);return n}
    private fun digest(data:ByteArray):ByteArray {
        val w=LongArray(64);w[14]=big(data,0,3);w[15]=big(data,3,4)
        for(i in 16..29){var value=schedule[i-16]
            if(i-2>=14)value+=if(i==16)sigma1(w[i-2]) xor 0x000b92c0L else sigma1(w[i-2])
            if(i-7>=14)value+=w[i-7]
            if(i-15>=14)value+=if(i==29)sigma0(w[i-15]) xor 0x059c0b80L else sigma0(w[i-15])
            w[i]=value and MASK
        }
        w[30]=(sigma1(w[28])+w[23]+sigma0(w[15])+w[14]+0xc9dc06a7L-constants[14]) and MASK
        expand(w,31);var state=add(initial,rounds(initialState,w,14))
        val length=57+data.size;val padding=Math.floorMod(55-length,64)
        val buffer=ByteBuffer.allocate(data.size-7+1+padding+8).order(ByteOrder.BIG_ENDIAN)
        buffer.put(data,7,data.size-7);buffer.put(0x80.toByte());repeat(padding){buffer.put(0)};buffer.putLong(length.toLong()*8)
        val padded=buffer.array()
        for(offset in padded.indices step 64){val block=LongArray(64)
            for(i in 0..15)block[i]=big(padded,offset+i*4,4)
            expand(block,16);state=add(state,rounds(state,block,0))}
        return ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).apply{state.forEach{putInt(it.toInt())}}.array()
    }
    fun generate(unixSeconds:Long=System.currentTimeMillis()/1000):String {
        val ticks=((unixSeconds+11644473600L)/300)*300*10000000
        val data=(ticks.toString()+CLIENT_TOKEN).toByteArray(Charsets.US_ASCII);val sha=digest(data)
        val key=ByteBuffer.wrap(sha).order(ByteOrder.LITTLE_ENDIAN)
        val a=(key.int.toLong() and MASK) or 1L;val b=(key.int.toLong() and MASK) or 1L
        val factors=longArrayOf((a*0x82893933L) and MASK,(b*0x82893933L) and MASK)
        val terms=coefficients.mapIndexed{i,x->(x*factors[i%2]) and MASK}.toMutableList();val off=offsets.toMutableList()
        val bytes=byteArrayOf(0)+data
        val input=ByteBuffer.wrap(bytes.copyOf(((bytes.size+7)/8)*8)).order(ByteOrder.LITTLE_ENDIAN);var index=0
        while(input.hasRemaining()){val word=input.int.toLong() and MASK
            var term=word*(if(index%2==0)a else b);var offset=rol(word)*(if(index%2==0)0xef0569fbL else 0xc31713dbL)
            if(index==0){term+=0xf2f90b1aL*factors[0];offset+=0x0b1a0000L}
            terms+=(term and MASK);off+=(offset and MASK);index++}
        var swap=0L;var last=0L;var state=0L;var acc=0L
        for(i in terms.indices step 2){val x=terms[i];val y=terms[i+1]
            var q=(rol((off[i]+x) and MASK)*0x76f50f34L) and MASK;swap+=(rol(q)*0xc3efea97L+q) and MASK
            q=(rol((off[i+1]+y) and MASK)*0x1881ce3cL) and MASK;last=(rol(q)*0x35bd1ec9L+q) and MASK;swap=(swap+last) and MASK
            state=(state*a+x) and MASK
            for(factor in longArrayOf(0xcf98b111L,0x87085b9fL,0x12ceb96dL,0x257e1d83L))state=(rol(state)*factor) and MASK
            acc+=state;var t=(state*b+y) and MASK;t=(rol(t)*0xa27416f5L) and MASK;t=(rol(t)*0xd38396ffL) and MASK
            state=(rol((rol(t)*0x7c932b89L) and MASK)*0xbfa49f69L) and MASK;acc=(acc+state) and MASK}
        val cs=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt((last xor state).toInt()).putInt((swap xor acc).toInt()).array()
        fun hex(bytes:ByteArray)=bytes.joinToString(""){String.format(java.util.Locale.ROOT,"%02X",it.toInt() and 255)}
        return hex(cs)+"-"+hex(sha)
    }
}
