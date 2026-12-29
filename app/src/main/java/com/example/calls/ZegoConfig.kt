package com.example.calls

import com.example.BuildConfig

object ZegoConfig {
    val appId: Long
        get() = BuildConfig.ZEGO_APP_ID.trim().toLongOrNull() ?: 0L

    val appSign: String
        get() = BuildConfig.ZEGO_APP_SIGN.trim()

    val isConfigured: Boolean
        get() = appId > 0L &&
            appSign.isNotBlank() &&
            !appSign.contains("YOUR_ZEGO", ignoreCase = true)
}
