package com.mplayer.local.data.source

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * 音源配置持久化:SharedPreferences("source_config")。
 * Task 7 设置页读写,Task 2~4 各源运行时读取。
 * 评审修复(提示级):写路径统一 KTX `edit {}`(apply 语义不变)。
 */
class SourceConfigStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var jamendoClientId: String
        get() = prefs.getString(KEY_JAMENDO_CLIENT_ID, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_JAMENDO_CLIENT_ID, value) }

    var webDavUrl: String
        get() = prefs.getString(KEY_WEBDAV_URL, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_WEBDAV_URL, value) }

    var webDavUser: String
        get() = prefs.getString(KEY_WEBDAV_USER, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_WEBDAV_USER, value) }

    /** 密码经 [CredentialCipher] 加密落盘(评审修复 A1);Keystore 异常自动降级明文,读写不阻断。 */
    var webDavPassword: String
        get() = CredentialCipher.decrypt(prefs.getString(KEY_WEBDAV_PASSWORD, "").orEmpty())
        set(value) = prefs.edit {
            putString(KEY_WEBDAV_PASSWORD, CredentialCipher.encrypt(value))
        }

    var customApiUrl: String
        get() = prefs.getString(KEY_CUSTOM_API_URL, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_CUSTOM_API_URL, value) }

    /** 合法域值 "GENERIC" / "NETEASE",未配置时默认 GENERIC。 */
    var customApiProfile: String
        get() = prefs.getString(KEY_CUSTOM_API_PROFILE, PROFILE_GENERIC) ?: PROFILE_GENERIC
        set(value) = prefs.edit { putString(KEY_CUSTOM_API_PROFILE, value) }

    /** 评审修复 A4:http:// 明文风险提示是否已展示过(只提示一次)。 */
    var cleartextHintShown: Boolean
        get() = prefs.getBoolean(KEY_CLEARTEXT_HINT_SHOWN, false)
        set(value) = prefs.edit { putBoolean(KEY_CLEARTEXT_HINT_SHOWN, value) }

    private companion object {
        const val PREFS_NAME = "source_config"
        const val KEY_JAMENDO_CLIENT_ID = "jamendo_client_id"
        const val KEY_WEBDAV_URL = "webdav_url"
        const val KEY_WEBDAV_USER = "webdav_user"
        const val KEY_WEBDAV_PASSWORD = "webdav_password"
        const val KEY_CUSTOM_API_URL = "custom_api_url"
        const val KEY_CUSTOM_API_PROFILE = "custom_api_profile"
        const val KEY_CLEARTEXT_HINT_SHOWN = "cleartext_hint_shown"
        const val PROFILE_GENERIC = "GENERIC"
    }
}
