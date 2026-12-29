package com.nuvio.tv.data.anilist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AniListTokenTest {
    @Test
    fun `takes a pasted token, also when wrapped or inside the address`() {
        assertEquals("aa.b_b.c-c", AniListConfig.parseToken(" aa.b_\nb.c-c "))
        assertEquals("aa.bb.cc", AniListConfig.parseToken("https://x/pin#access_token=aa.bb.cc&token_type=Bearer"))
    }

    @Test
    fun `refuses anything else`() {
        assertNull(AniListConfig.parseToken(null))
        assertNull(AniListConfig.parseToken(""))
        assertNull(AniListConfig.parseToken("https://anilist.co/home"))
        assertNull(AniListConfig.parseToken("my password"))
    }
}
