package com.hanversion.bilimusic.android.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * WBI 签名对拍。
 *
 * 期望值由独立的 Python 实现计算，并已用同一算法对 B 站线上搜索接口验证（code = 0）。
 */
class WbiTest {

    private val imgKey = "7cd084941338484aae1ad9425b84077c"
    private val subKey = "4932caff0ff746eab6f01bf08b70ac45"

    @Test
    fun mixinKeyMatchesReference() {
        assertEquals("ea1db124af3c7062474693fa704f4ff8", Wbi.mixinKey(imgKey, subKey))
    }

    @Test
    fun signedQueryMatchesReference() {
        val query = Wbi.signedQuery(
            params = mapOf("foo" to "114", "bar" to "514", "baz" to "1919810"),
            mixinKey = Wbi.mixinKey(imgKey, subKey),
            wts = 1702204169,
        )
        assertEquals("bar=514&baz=1919810&foo=114&wts=1702204169&w_rid=6149fdadf571698ca7e6a567265cd0ee", query)
    }

    @Test
    fun encodeMatchesEncodeURIComponent() {
        assertEquals("%E5%91%A8%E6%9D%B0%E4%BC%A6%20%E7%89%88", Wbi.encode("周杰伦 版"))
        assertEquals("a-b_c.d~e", Wbi.encode("a-b_c.d~e"))
        assertEquals("a%26b%3Dc", Wbi.encode("a&b=c"))
    }

    @Test
    fun md5MatchesReference() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", Wbi.md5(""))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Wbi.md5("abc"))
    }

    @Test
    fun signedQueryStripsReservedCharacters() {
        val query = Wbi.signedQuery(
            params = mapOf("keyword" to "a!b'c(d)e*f"),
            mixinKey = Wbi.mixinKey(imgKey, subKey),
            wts = 1702204169,
        )
        assertEquals("keyword=abcdef&wts=1702204169", query.substringBefore("&w_rid="))
    }
}
