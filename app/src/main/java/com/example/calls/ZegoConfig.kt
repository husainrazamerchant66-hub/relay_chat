package com.example.calls

import com.example.BuildConfig

object ZegoConfig {
    val appId: Long
        get() = BuildConfig.ZEGO_APP_ID
            .trim()
            .trim('"', '\'')
            .toLongOrNull() ?: 0L

    val appSign: String
        get() = BuildConfig.ZEGO_APP_SIGN
            .trim()
            .trim('"', '\'')

    val isConfigured: Boolean
        get() = appId > 0L &&
            appSign.isNotBlank() &&
            !appSign.contains("YOUR_ZEGO", ignoreCase = true)

    /**
     * ZEGOCLOUD requires callID and userID to contain only letters, digits, or underscores.
     */
    fun sanitizeId(raw: String?): String {
        return raw.orEmpty()
            .trim()
            .replace(Regex("[^a-zA-Z0-9_]"), "")
    }
}
