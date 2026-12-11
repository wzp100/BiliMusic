package com.hanversion.bilimusic.android.core

import java.security.MessageDigest

/**
 * WBI 签名。
 *
 * w_rid = md5(按字典序排序的 query + mixinKey)，mixinKey 由 nav 返回的
 * img_key / sub_key 经固定置换表重排得到。密钥每日轮换，调用方缓存 6 小时。
 */
object Wbi {
    private val MIXIN_KEY_ENC_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61,
        26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36,
        20, 34, 44, 52,
    )

    private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~"
    private val STRIP_CHARS = Regex("[!'()*]")

    fun mixinKey(imgKey: String, subKey: String): String {
        val orig = imgKey + subKey
        val builder = StringBuilder()
        for (index in MIXIN_KEY_ENC_TAB) {
            if (index < orig.length) builder.append(orig[index])
        }
        return builder.substring(0, minOf(32, builder.length))
    }

    /** 返回已签名的 query 串（含 wts、w_rid）。 */
    fun signedQuery(
        params: Map<String, String>,
        mixinKey: String,
        wts: Long = System.currentTimeMillis() / 1000,
    ): String {
        val signed = params.toMutableMap()
        signed["wts"] = wts.toString()
        val query = signed.entries
            .sortedBy { it.key }
            .joinToString("&") { (key, value) ->
                "${encode(key)}=${encode(STRIP_CHARS.replace(value, ""))}"
            }
        val rid = md5(query + mixinKey)
        return "$query&w_rid=$rid"
    }

    /** 等价于 JS 的 encodeURIComponent。 */
    fun encode(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val builder = StringBuilder(bytes.size)
        for (byte in bytes) {
            val ch = (byte.toInt() and 0xff).toChar()
            if (UNRESERVED.indexOf(ch) >= 0) {
                builder.append(ch)
            } else {
                builder.append('%')
                builder.append(HEX[(byte.toInt() shr 4) and 0xf])
                builder.append(HEX[byte.toInt() and 0xf])
            }
        }
        return builder.toString()
    }

    private val HEX = "0123456789ABCDEF".toCharArray()

    fun md5(value: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        val builder = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val v = byte.toInt() and 0xff
            // w_rid 必须是小写十六进制，B 站服务端按小写比对。
            builder.append(LOWER_HEX[v shr 4])
            builder.append(LOWER_HEX[v and 0xf])
        }
        return builder.toString()
    }

    private val LOWER_HEX = "0123456789abcdef".toCharArray()
}
