package com.example.data

import androidx.compose.runtime.Immutable

@Immutable
data class AuthUser(
    val id: String,
    val displayName: String,
    val username: String,
    val avatarUrl: String? = null
) {
    val safeHandle: String
        get() = if (username.startsWith("@")) username else "@$username"

    val initials: String
        get() {
            val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return when {
                parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
                parts.size == 1 -> parts[0].take(2).uppercase()
                username.isNotEmpty() -> username.take(2).uppercase()
                else -> "ME"
            }
        }
}

@Immutable
data class AuthSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSec: Long,
    val user: AuthUser
) {
    fun isExpiringSoon(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        return expiresAtEpochSec > 0L && nowEpochSec >= expiresAtEpochSec - 90L
    }
}

@Immutable
data class Profile(
    val id: String,
    val displayName: String,
    val username: String,
    val avatarUrl: String? = null
) {
    val safeHandle: String
        get() = if (username.startsWith("@")) username else "@$username"

    val initials: String
        get() {
            val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return when {
                parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
                parts.size == 1 -> parts[0].take(2).uppercase()
                username.isNotEmpty() -> username.take(2).uppercase()
                else -> "?"
            }
        }
}

enum class MessageType(val wireValue: String) {
    TEXT("text"),
    IMAGE("image"),
    VIDEO("video"),
    AUDIO("audio"),
    LOCATION("location");

    companion object {
        fun fromWire(value: String?): MessageType {
            return when (value?.lowercase()?.trim()) {
                "image", "photo" -> IMAGE
                "video" -> VIDEO
                "audio", "voice", "voice_note" -> AUDIO
                "location", "pin" -> LOCATION
                else -> TEXT
            }
        }
    }
}

@Immutable
data class LocationPin(
    val latitude: Double,
    val longitude: Double,
    val label: String = "Shared location"
) {
    fun toEncodedContent(): String {
        val cleanLabel = label.replace("\n", " ").trim().ifEmpty { "Shared location" }
        return String.format(
            java.util.Locale.US,
            "%s%.6f,%.6f|%s",
            LOCATION_PREFIX,
            latitude,
            longitude,
            cleanLabel
        )
    }

    companion object {
        const val LOCATION_PREFIX = "relay-loc:"

        fun parse(content: String?, latCol: Double? = null, lngCol: Double? = null): LocationPin? {
            if (latCol != null && lngCol != null && isValidCoordinate(latCol, lngCol)) {
                val label = content?.takeIf { it.isNotBlank() && !it.startsWith(LOCATION_PREFIX) }
                    ?: "Shared location"
                return LocationPin(latCol, lngCol, label)
            }
            val raw = content?.trim() ?: return null
            if (!raw.startsWith(LOCATION_PREFIX)) return null
            val payload = raw.removePrefix(LOCATION_PREFIX)
            val split = payload.split("|", limit = 2)
            val coords = split[0].split(",", limit = 2)
            if (coords.size != 2) return null
            val lat = coords[0].trim().toDoubleOrNull() ?: return null
            val lng = coords[1].trim().toDoubleOrNull() ?: return null
            if (!isValidCoordinate(lat, lng)) return null
            val label = split.getOrNull(1)?.trim().orEmpty().ifEmpty { "Shared location" }
            return LocationPin(lat, lng, label)
        }

        fun isValidCoordinate(lat: Double, lng: Double): Boolean {
            return lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
        }
    }
}

@Immutable
data class ChatMember(
    val chatId: String,
    val userId: String,
    val role: String = "member",
    val lastReadAt: String? = null,
    val profile: Profile? = null
)

@Immutable
data class ChatMessage(
    val id: String,
    val chatId: String,
    val senderId: String,
    val content: String,
    val messageType: MessageType,
    val mediaPath: String? = null,
    val signedMediaUrl: String? = null,
    val locationPin: LocationPin? = null,
    val durationMs: Long? = null,
    val createdAt: String,
    val createdAtMillis: Long,
    val senderProfile: Profile? = null,
    val localPreviewUri: String? = null,
    val uploadProgress: Float? = null,
    val isCompressing: Boolean = false
) {
    val isPending: Boolean
        get() = uploadProgress != null || isCompressing || id.startsWith("pending-")
    fun previewText(currentUserId: String?): String {
        val prefix = if (currentUserId != null && senderId == currentUserId) "You: " else ""
        val body = when (messageType) {
            MessageType.IMAGE -> "Photo"
            MessageType.VIDEO -> "Video"
            MessageType.AUDIO -> {
                val secs = ((durationMs ?: 0L) / 1000L).coerceAtLeast(0L)
                if (secs > 0) "Voice note (${formatDuration(secs * 1000L)})" else "Voice note"
            }
            MessageType.LOCATION -> locationPin?.label?.ifBlank { "Location pin" } ?: "Location pin"
            MessageType.TEXT -> content.ifBlank { "Message" }
        }
        return "$prefix$body"
    }
}

@Immutable
data class ChatSummary(
    val id: String,
    val isGroup: Boolean,
    val name: String?,
    val avatarUrl: String?,
    val createdAt: String,
    val lastMessage: ChatMessage?,
    val unreadCount: Int,
    val members: List<ChatMember>,
    val myLastReadAt: String?,
    val otherMember: Profile?
) {
    fun displayTitle(): String {
        return if (isGroup) {
            name?.takeIf { it.isNotBlank() } ?: "Group Chat"
        } else {
            otherMember?.displayName?.takeIf { it.isNotBlank() }
                ?: otherMember?.safeHandle
                ?: name?.takeIf { it.isNotBlank() }
                ?: "Direct Message"
        }
    }

    val sortTimestampMillis: Long
        get() = lastMessage?.createdAtMillis ?: parseIsoToMillis(createdAt)

    val initials: String
        get() {
            if (!isGroup && otherMember != null) return otherMember.initials
            val title = displayTitle()
            val parts = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return when {
                parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
                parts.size == 1 -> parts[0].take(2).uppercase()
                else -> "G"
            }
        }
}

enum class ChatFilter(val label: String) {
    ALL("All"),
    UNREAD("Unread"),
    DIRECT("Direct"),
    GROUPS("Groups")
}

sealed interface AppScreen {
    data object ChatList : AppScreen
    data object Profile : AppScreen
    data class Conversation(val chatId: String) : AppScreen
    data class GroupInfo(val chatId: String) : AppScreen
}

enum class CallType(val wireValue: String) {
    AUDIO("audio"),
    VIDEO("video");

    companion object {
        fun fromWire(value: String?): CallType {
            return when (value?.lowercase()?.trim()) {
                "video" -> VIDEO
                else -> AUDIO
            }
        }
    }
}

@Immutable
data class CallRecord(
    val id: String,
    val chatId: String,
    val callerId: String,
    val callType: CallType,
    val status: String,
    val createdAt: String,
    val createdAtMillis: Long,
    val callerProfile: Profile? = null,
    val chatTitle: String? = null,
    val isGroup: Boolean = false
)

