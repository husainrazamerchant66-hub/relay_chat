package com.example.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

object NotificationHelper {
    private const val TAG = "RelayNotifications"

    const val CHANNEL_ID_MESSAGES = "messages"
    const val EXTRA_CHAT_ID = "chat_id"
    const val EXTRA_CHAT_ID_CAMEL = "chatId"

    @Volatile
    var activeChatId: String? = null

    fun ensureMessageChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val name = context.getString(R.string.notification_channel_messages_name)
        val description = context.getString(R.string.notification_channel_messages_description)
        val channel = NotificationChannel(
            CHANNEL_ID_MESSAGES,
            name,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            this.description = description
            enableVibration(true)
            enableLights(true)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    fun extractChatIdFromIntent(intent: Intent?): String? {
        if (intent == null) return null
        return intent.getStringExtra(EXTRA_CHAT_ID)?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(EXTRA_CHAT_ID_CAMEL)?.takeIf { it.isNotBlank() }
    }

    fun showMessageNotification(
        context: Context,
        chatId: String?,
        senderName: String,
        messagePreview: String
    ) {
        ensureMessageChannel(context)
        if (!hasNotificationPermission(context)) {
            Log.d(TAG, "Skipping notification because POST_NOTIFICATIONS is not granted.")
            return
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!chatId.isNullOrBlank()) {
                putExtra(EXTRA_CHAT_ID, chatId)
            }
        }
        val notificationId = chatId?.hashCode() ?: (System.currentTimeMillis() and 0x7FFFFFFF).toInt()
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = senderName.trim().ifEmpty { context.getString(R.string.app_name) }
        val body = messagePreview.trim().ifEmpty { "New message" }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(ContextCompat.getColor(context, R.color.relay_notification_accent))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }.onFailure { err ->
            Log.w(TAG, "Failed to post message notification: ${err.message}")
        }
    }

    fun isFirebaseInitialized(context: Context): Boolean {
        return runCatching {
            FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null
        }.getOrDefault(false)
    }

    suspend fun fetchFcmTokenOrNull(context: Context): String? {
        if (!isFirebaseInitialized(context)) {
            Log.w(TAG, "Firebase is not configured (missing google-services.json); skipping FCM token fetch.")
            return null
        }
        return suspendCancellableCoroutine { cont ->
            runCatching {
                FirebaseMessaging.getInstance().token
                    .addOnSuccessListener { token ->
                        if (cont.isActive) cont.resume(token?.takeIf { it.isNotBlank() })
                    }
                    .addOnFailureListener { err ->
                        Log.w(TAG, "Failed to fetch FCM token: ${err.message}")
                        if (cont.isActive) cont.resume(null)
                    }
            }.onFailure { err ->
                Log.w(TAG, "FirebaseMessaging unavailable: ${err.message}")
                if (cont.isActive) cont.resume(null)
            }
        }
    }
}
