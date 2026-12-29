package com.example.calls

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.example.data.CallType

object CallLauncher {

    private const val ROOM_BASE_PREFIX = "https://riot.im_"

    fun buildRoomUrl(chatId: String, callType: CallType): String {
        val cleanChatId = chatId.replace("-", "").trim()
        val base = "$ROOM_BASE_PREFIX$cleanChatId"
        return when (callType) {
            CallType.AUDIO -> "$base#config.prejoinPageEnabled=false&config.startWithVideoMuted=true"
            CallType.VIDEO -> "$base#config.prejoinPageEnabled=false"
        }
    }

    fun openCallUrl(context: Context, url: String): Result<Unit> {
        val uri = runCatching { Uri.parse(url) }.getOrElse { return Result.failure(it) }

        val customTabResult = runCatching {
            val customTabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
            if (context !is Activity) {
                customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            customTabsIntent.launchUrl(context, uri)
        }
        if (customTabResult.isSuccess) return customTabResult

        return runCatching {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(fallbackIntent)
        }
    }
}
