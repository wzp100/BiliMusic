package com.hanversion.bilimusic.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RsaEncryptTest {

    // B 站登录页下发的公钥（公开值，仅用于测试加密流程）。
    private val publicKey = """
        -----BEGIN PUBLIC KEY-----
        MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDjb4V7EidX/ym28t2ybo0U6t0n
        6p4ej8VjqKHg100va6jkNbNTrLQqMCQCAYtXMXXp2Fwkk6WR+12N9zknLjf+C9sx
        /+l48mjUU8RqahiFD1XT/u2e0m2EN029OhCgkHx3Fc/KlFSIbak93EH/XlYis0w+
        Xl69GV6klzgxW6d2xQIDAQAB
        -----END PUBLIC KEY-----
    """.trimIndent()

    @Test
    fun encryptsSaltAndPasswordToBase64Block() {
        val encrypted = RsaEncrypt.encrypt(publicKey, "9773d106a67e27d6BiShi22332323")
        val bytes = Base64.getDecoder().decode(encrypted)
        // 1024 位密钥，PKCS#1 v1.5 填充后密文固定 128 字节。
        assertEquals(128, bytes.size)
    }

    @Test
    fun paddingIsRandomized() {
        val first = RsaEncrypt.encrypt(publicKey, "saltpassword")
        val second = RsaEncrypt.encrypt(publicKey, "saltpassword")
        assertNotEquals(first, second)
    }

    @Test
    fun acceptsKeyWithoutPemEnvelope() {
        val body = publicKey
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .trim()
        assertTrue(RsaEncrypt.encrypt(body, "abc").isNotEmpty())
    }
}
