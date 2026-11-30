package com.eloise.app.core

import com.eloise.app.core.provider.EdgeToken
import com.eloise.app.core.provider.EdgeTtsAdapter
import org.junit.Assert.*
import org.junit.Test

class EdgeProtocolTest {
    @Test fun currentProtocolMatchesUpstreamFixedTimeVectors() {
        assertEquals("52BC7A17B50DFEC9-28C4394775C8751CD2F6859C030C06DB1489ACAB3B3A7651831FC26895177ED6",EdgeToken.generate(0))
        assertEquals("2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",EdgeToken.generate(1700000000))
        assertEquals("99E54519B490BE5C-E162DB0977FBDCB9B86DD8148BF1BCDC3C0303176CE39852A42B415935C20654",EdgeToken.generate(1800000000))
    }
    @Test fun ssmlEscapesUserTextAndLongChunksPreserveUnicode() {
        assertEquals("&lt;voice&gt;&amp;&apos;&quot;",EdgeTtsAdapter.escape("<voice>&'\""))
        val text="Hello 世界 🎉 ".repeat(1800)
        val chunks=EdgeTtsAdapter.splitText(text)
        assertTrue(chunks.all{it.toByteArray().size<=3010})
        assertEquals(text.trim().replace(Regex("\\s+")," "),chunks.joinToString(" ").trim().replace(Regex("\\s+")," "))
        assertFalse(chunks.any{it.contains('\uFFFD')})
    }
}
