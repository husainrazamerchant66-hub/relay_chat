package com.example.notifications

import android.util.Log
import com.example.data.SecureSessionStore
import com.example.data.SupabaseClient
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class RelayFirebaseMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        if (token.isBlank()) return

        serviceScope.launch {
            runCatching {
                val sessionStore = SecureSessionStore(applicationContext)
                val supabase = SupabaseClient(sessionStore)
                if (!supabase.isConfigured) return@launch
                val session = supabase.ensureValidSession() ?: return@launch
                supabase.updateFcmToken(session.user.id, token)
            }.onFailure { err ->
                Log.w(TAG, "Unable to sync refreshed FCM token: ${err.message}")
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val data = remoteMessage.data
        val chatId = data[NotificationHelper.EXTRA_CHAT_ID]
            ?.takeIf { it.isNotBlank() }
            ?: data[NotificationHelper.EXTRA_CHAT_ID_CAMEL]?.takeIf { it.isNotBlank() }

        // Avoid alerting the user when they are already reading this conversation.
        if (chatId != null && chatId == NotificationHelper.activeChatId) {
            return
        }

        val senderName = data["sender_name"]
            ?.takeIf { it.isNotBlank() }
            ?: data["senderName"]?.takeIf { it.isNotBlank() }
            ?: data["title"]?.takeIf { it.isNotBlank() }
            ?: remoteMessage.notification?.title?.takeIf { it.isNotBlank() }
            ?: "Relay"

        val messagePreview = data["message_preview"]
            ?.takeIf { it.isNotBlank() }
            ?: data["messagePreview"]?.takeIf { it.isNotBlank() }
            ?: data["message"]?.takeIf { it.isNotBlank() }
            ?: data["body"]?.takeIf { it.isNotBlank() }
            ?: remoteMessage.notification?.body?.takeIf { it.isNotBlank() }
            ?: "New message"

        NotificationHelper.showMessageNotification(
            context = applicationContext,
            chatId = chatId,
            senderName = senderName,
            messagePreview = messagePreview
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private const val TAG = "RelayFcmService"
    }
}
