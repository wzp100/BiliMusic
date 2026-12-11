package com.hanversion.bilimusic.android.core

import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

/**
 * 登录密码加密。
 *
 * B 站要求把「盐值 + 明文密码」用登录页下发的 RSA 公钥（PKCS#1 v1.5）加密后
 * 以 base64 形式提交。盐值有效期只有 20 秒，因此每次登录都要重新取公钥。
 */
object RsaEncrypt {

    fun encrypt(publicKeyPem: String, plain: String): String {
        val base64 = publicKeyPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s"), "")
        val keyBytes = Base64.getDecoder().decode(base64)
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }
}
