package com.hanversion.bilimusic.android.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WebDAV 密码存储。
 *
 * Apple 端使用系统钥匙串；Android 端用 EncryptedSharedPreferences，
 * 配置文件里只保存地址与账号，不落明文密码。
 */
@Singleton
class CredentialsStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "bilimusic_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse {
        // 极少数设备上密钥库不可用时退回普通偏好，保证功能可用。
        context.getSharedPreferences("bilimusic_secure_fallback", Context.MODE_PRIVATE)
    }

    fun read(): String? = prefs.getString(KEY, null)

    fun save(value: String): Boolean {
        if (value.isEmpty()) {
            delete()
            return true
        }
        return prefs.edit().putString(KEY, value).commit()
    }

    fun delete() {
        prefs.edit().remove(KEY).apply()
    }

    private companion object {
        const val KEY = "webdav_password"
    }
}
