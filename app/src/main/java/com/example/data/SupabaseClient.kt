package com.example.data

import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SignUpResult(
    val session: AuthSession?,
    val requiresEmailConfirmation: Boolean
)

sealed interface RealtimeEvent {
    data object DataChanged : RealtimeEvent
    data class CallChanged(val eventType: String, val call: CallRecord) : RealtimeEvent
}

class SupabaseException(
    override val message: String,
    val statusCode: Int = 0,
    val code: String? = null
) : Exception(message)

class SupabaseClient(
    private val sessionStore: SecureSessionStore
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val rawUrl: String = BuildConfig.VITE_SUPABASE_URL.trim().trimEnd('/')
    private val publishableKey: String = BuildConfig.VITE_SUPABASE_PUBLISHABLE_KEY.trim()

    val isConfigured: Boolean
        get() = rawUrl.startsWith("https://") &&
            !rawUrl.contains("YOUR_PROJECT", ignoreCase = true) &&
            publishableKey.isNotBlank() &&
            !publishableKey.contains("YOUR_SUPABASE", ignoreCase = true)

    private val refreshMutex = Mutex()
    private val signedUrlCache = ConcurrentHashMap<String, CachedSignedUrl>()
    private val profileCache = ConcurrentHashMap<String, Profile>()

    @Volatile
    var currentSession: AuthSession? = sessionStore.load()
        private set

    private data class CachedSignedUrl(
        val url: String,
        val expiresAtMs: Long
    )

    // -------------------------------------------------------------------------
    // Authentication (Username + Password)
    // -------------------------------------------------------------------------

    suspend fun signUpWithUsername(
        username: String,
        password: String,
        displayName: String
    ): SignUpResult = withContext(Dispatchers.IO) {
        ensureConfigured()
        val normalizedUsername = normalizeUsername(username)
        val cleanName = displayName.trim()
        require(cleanName.isNotEmpty()) { "Display name is required." }
        require(normalizedUsername.length in 3..24) {
            "Username must be 3–24 characters using letters, numbers, or underscores."
        }
        require(password.length >= 6) {
            "Password must be at least 6 characters."
        }

        val available = runCatching { isUsernameAvailable(normalizedUsername) }.getOrDefault(true)
        if (!available) {
            throw SupabaseException("That @username is already taken. Try another one.")
        }

        val internalId = usernameToInternalEmail(normalizedUsername)
        val payload = JSONObject().apply {
            put("email", internalId)
            put("password", password)
            put("data", JSONObject().apply {
                put("display_name", cleanName)
                put("username", normalizedUsername)
            })
        }

        val request = Request.Builder()
            .url("$rawUrl/auth/v1/signup")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("apikey", publishableKey)
            .header("Content-Type", "application/json")
            .build()

        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Unable to create account.")
        }

        val obj = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
        val accessToken = obj.optString("access_token")
        val userObj = obj.optJSONObject("user")

        if (accessToken.isBlank() || userObj == null) {
            return@withContext SignUpResult(session = null, requiresEmailConfirmation = true)
        }

        val session = parseAuthSession(
            obj,
            fallbackDisplayName = cleanName,
            fallbackUsername = normalizedUsername
        )
        saveSession(session)

        upsertProfile(
            id = session.user.id,
            displayName = cleanName,
            username = normalizedUsername
        )
        SignUpResult(session = session, requiresEmailConfirmation = false)
    }

    suspend fun signInWithUsername(
        username: String,
        password: String
    ): AuthSession = withContext(Dispatchers.IO) {
        ensureConfigured()
        val normalizedUsername = normalizeUsername(username)
        require(normalizedUsername.length in 3..24) {
            "Enter a valid @username (3–24 characters)."
        }
        require(password.isNotEmpty()) { "Enter your password." }

        val internalId = usernameToInternalEmail(normalizedUsername)
        val payload = JSONObject().apply {
            put("email", internalId)
            put("password", password)
        }

        val request = Request.Builder()
            .url("$rawUrl/auth/v1/token?grant_type=password")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("apikey", publishableKey)
            .header("Content-Type", "application/json")
            .build()

        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Incorrect @username or password.")
        }

        val obj = JSONObject(body)
        val session = parseAuthSession(obj, fallbackUsername = normalizedUsername)
        saveSession(session)

        val profile = runCatching { fetchProfileById(session.user.id) }.getOrNull()
        val hydrated = if (profile != null) {
            val signedAvatar = resolveAvatarUrl(profile.avatarUrl)
            session.copy(
                user = session.user.copy(
                    displayName = profile.displayName.ifBlank { session.user.displayName },
                    username = profile.username.ifBlank { normalizedUsername },
                    avatarUrl = signedAvatar
                )
            )
        } else {
            runCatching {
                upsertProfile(
                    id = session.user.id,
                    displayName = session.user.displayName.ifBlank { normalizedUsername },
                    username = normalizedUsername
                )
            }
            session
        }
        saveSession(hydrated)
        hydrated
    }

    suspend fun updatePassword(newPassword: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ensureConfigured()
            require(newPassword.length >= 6) {
                "Password must be at least 6 characters."
            }
            val token = requireAccessToken()
            val payload = JSONObject().apply { put("password", newPassword) }
            val request = Request.Builder()
                .url("$rawUrl/auth/v1/user")
                .put(payload.toString().toRequestBody(jsonMediaType))
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .build()
            val (status, body) = executeForString(request)
            if (status !in 200..299) {
                throw parseSupabaseError(status, body, "Unable to update password.")
            }
        }
    }

    suspend fun uploadAvatar(userId: String, jpegBytes: ByteArray): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureConfigured()
                val token = requireAccessToken()
                val safeUserId = sanitizePathSegment(userId)
                val objectPath = "avatars/$safeUserId/avatar.jpg"

                val uploadReq = Request.Builder()
                    .url("$rawUrl/storage/v1/object/$MEDIA_BUCKET/$objectPath")
                    .post(jpegBytes.toRequestBody("image/jpeg".toMediaType()))
                    .header("apikey", publishableKey)
                    .header("Authorization", "Bearer $token")
                    .header("x-upsert", "true")
                    .header("Content-Type", "image/jpeg")
                    .build()
                val (uploadStatus, uploadBody) = executeForString(uploadReq)
                if (uploadStatus !in 200..299) {
                    throw parseSupabaseError(uploadStatus, uploadBody, "Avatar upload failed.")
                }

                // Patch profiles.avatar_url with storage path
                val patchPayload = JSONObject().apply { put("avatar_url", objectPath) }
                val patchReq = Request.Builder()
                    .url("$rawUrl/rest/v1/profiles?id=eq.${urlEncode(userId)}")
                    .patch(patchPayload.toString().toRequestBody(jsonMediaType))
                    .header("apikey", publishableKey)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .header("Content-Type", "application/json")
                    .build()
                val (patchStatus, patchBody) = executeForString(patchReq)
                if (patchStatus !in 200..299) {
                    throw parseSupabaseError(patchStatus, patchBody, "Unable to save profile photo path.")
                }

                // Invalidate old cached URL and sign a fresh one
                signedUrlCache.remove(objectPath)
                val signedUrl = getSignedUrl(objectPath, expiresInSec = 3600)

                // Update in-memory caches and persisted session
                profileCache[userId]?.let { existing ->
                    profileCache[userId] = existing.copy(avatarUrl = signedUrl)
                }
                currentSession?.let { session ->
                    if (session.user.id == userId) {
                        saveSession(
                            session.copy(user = session.user.copy(avatarUrl = signedUrl))
                        )
                    }
                }
                signedUrl
            }
        }

    suspend fun refreshCurrentUserProfileAvatar(userId: String): String? =
        withContext(Dispatchers.IO) {
            val profile = runCatching { fetchProfileById(userId) }.getOrNull() ?: return@withContext null
            val resolved = resolveAvatarUrl(profile.avatarUrl)
            currentSession?.let { session ->
                if (session.user.id == userId && session.user.avatarUrl != resolved) {
                    saveSession(session.copy(user = session.user.copy(avatarUrl = resolved)))
                }
            }
            resolved
        }

    private suspend fun resolveAvatarUrl(raw: String?): String? {
        val clean = raw?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return null
        if (clean.startsWith("https://")) return clean
        return runCatching { getSignedUrl(clean) }.getOrNull()
    }

    private suspend fun hydrateProfileAvatars(profiles: List<Profile>): List<Profile> {
        val paths = profiles.mapNotNull { it.avatarUrl }
            .filter { it.isNotBlank() && !it.startsWith("https://") }
            .distinct()
        if (paths.isEmpty()) return profiles
        val signedMap = runCatching { getSignedUrls(paths) }.getOrDefault(emptyMap())
        return profiles.map { p ->
            val raw = p.avatarUrl
            val resolved = if (raw != null && !raw.startsWith("https://")) {
                signedMap[raw] ?: p.avatarUrl
            } else raw
            p.copy(avatarUrl = resolved).also { profileCache[it.id] = it }
        }
    }

    suspend fun ensureValidSession(): AuthSession? = withContext(Dispatchers.IO) {
        val existing = currentSession ?: return@withContext null
        if (!existing.isExpiringSoon() || existing.refreshToken.isBlank()) {
            return@withContext existing
        }
        refreshMutex.withLock {
            val latest = currentSession ?: return@withLock null
            if (!latest.isExpiringSoon()) return@withLock latest
            runCatching { refreshSession(latest) }.getOrElse {
                clearSession()
                null
            }
        }
    }

    private fun refreshSession(session: AuthSession): AuthSession {
        val payload = JSONObject().apply { put("refresh_token", session.refreshToken) }
        val request = Request.Builder()
            .url("$rawUrl/auth/v1/token?grant_type=refresh_token")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("apikey", publishableKey)
            .header("Content-Type", "application/json")
            .build()
        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Session expired. Please sign in again.")
        }
        val refreshed = parseAuthSession(
            JSONObject(body),
            fallbackDisplayName = session.user.displayName,
            fallbackUsername = session.user.username
        )
        saveSession(refreshed)
        return refreshed
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val token = currentSession?.accessToken
        if (isConfigured && !token.isNullOrBlank()) {
            runCatching {
                val request = Request.Builder()
                    .url("$rawUrl/auth/v1/logout")
                    .post("{}".toRequestBody(jsonMediaType))
                    .header("apikey", publishableKey)
                    .header("Authorization", "Bearer $token")
                    .build()
                executeForString(request)
            }
        }
        clearSession()
    }

    private fun saveSession(session: AuthSession) {
        currentSession = session
        sessionStore.save(session)
    }

    private fun clearSession() {
        currentSession = null
        sessionStore.clear()
        signedUrlCache.clear()
        profileCache.clear()
    }

    // -------------------------------------------------------------------------
    // Profiles
    // -------------------------------------------------------------------------

    private fun isUsernameAvailable(username: String): Boolean {
        val encoded = urlEncode(username)
        val request = Request.Builder()
            .url("$rawUrl/rest/v1/profiles?select=id&username=eq.$encoded&limit=1")
            .get()
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer ${currentSession?.accessToken ?: publishableKey}")
            .build()
        val (status, body) = executeForString(request)
        if (status !in 200..299) return true
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return true
        return arr.length() == 0
    }

    suspend fun upsertProfile(
        id: String,
        displayName: String,
        username: String
    ): Profile = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val payload = JSONObject().apply {
            put("id", id)
            put("display_name", displayName.trim())
            put("username", normalizeUsername(username))
        }
        val request = Request.Builder()
            .url("$rawUrl/rest/v1/profiles?on_conflict=id")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .header("Prefer", "resolution=merge-duplicates,return=representation")
            .header("Content-Type", "application/json")
            .build()

        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Unable to save profile.")
        }
        val arr = runCatching { JSONArray(body) }.getOrNull()
        val profile = if (arr != null && arr.length() > 0) {
            parseProfile(arr.getJSONObject(0))
        } else {
            Profile(id = id, displayName = displayName, username = normalizeUsername(username))
        }
        profileCache[profile.id] = profile
        profile
    }

    suspend fun fetchProfileById(userId: String): Profile? = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val request = Request.Builder()
            .url("$rawUrl/rest/v1/profiles?select=*&id=eq.${urlEncode(userId)}&limit=1")
            .get()
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .build()
        val (status, body) = executeForString(request)
        if (status !in 200..299) return@withContext null
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return@withContext null
        if (arr.length() == 0) return@withContext null
        parseProfile(arr.getJSONObject(0)).also { profileCache[it.id] = it }
    }

    suspend fun updateFcmToken(userId: String, fcmToken: String?): Boolean =
        withContext(Dispatchers.IO) {
            if (!isConfigured || userId.isBlank()) return@withContext false
            val token = runCatching { requireAccessToken() }.getOrNull() ?: return@withContext false
            val payload = JSONObject().apply {
                if (fcmToken.isNullOrBlank()) {
                    put("fcm_token", JSONObject.NULL)
                } else {
                    put("fcm_token", fcmToken.trim())
                }
            }
            val request = Request.Builder()
                .url("$rawUrl/rest/v1/profiles?id=eq.${urlEncode(userId)}")
                .patch(payload.toString().toRequestBody(jsonMediaType))
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .header("Prefer", "return=minimal")
                .header("Content-Type", "application/json")
                .build()
            val (status, _) = runCatching { executeForString(request) }.getOrDefault(0 to "")
            status in 200..299
        }

    suspend fun fetchProfiles(query: String = "", excludeUserId: String? = null): List<Profile> =
        withContext(Dispatchers.IO) {
            val token = requireAccessToken()
            val request = Request.Builder()
                .url("$rawUrl/rest/v1/profiles?select=*&order=display_name.asc&limit=200")
                .get()
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .build()
            val (status, body) = executeForString(request)
            if (status !in 200..299) {
                throw parseSupabaseError(status, body, "Unable to load users.")
            }
            val arr = JSONArray(body)
            val normalizedQuery = query.trim().removePrefix("@").lowercase()
            val rawList = buildList {
                for (i in 0 until arr.length()) {
                    val p = parseProfile(arr.getJSONObject(i))
                    if (excludeUserId != null && p.id == excludeUserId) continue
                    if (normalizedQuery.isNotEmpty()) {
                        val matches = p.displayName.lowercase().contains(normalizedQuery) ||
                            p.username.lowercase().contains(normalizedQuery)
                        if (!matches) continue
                    }
                    add(p)
                }
            }
            hydrateProfileAvatars(rawList)
        }

    // -------------------------------------------------------------------------
    // Chats & Members
    // -------------------------------------------------------------------------

    suspend fun fetchChatSummaries(currentUserId: String): List<ChatSummary> =
        withContext(Dispatchers.IO) {
            val token = requireAccessToken()
            // 1. Fetch all chat memberships for the current user
            val myMembersReq = Request.Builder()
                .url("$rawUrl/rest/v1/chat_members?select=*&user_id=eq.${urlEncode(currentUserId)}")
                .get()
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .build()
            val (mStatus, mBody) = executeForString(myMembersReq)
            if (mStatus !in 200..299) {
                throw parseSupabaseError(mStatus, mBody, "Unable to load chats.")
            }
            val myMemberArr = JSONArray(mBody)
            if (myMemberArr.length() == 0) return@withContext emptyList()

            val myMemberByChat = mutableMapOf<String, ChatMember>()
            val chatIds = mutableListOf<String>()
            for (i in 0 until myMemberArr.length()) {
                val member = parseChatMember(myMemberArr.getJSONObject(i))
                myMemberByChat[member.chatId] = member
                chatIds.add(member.chatId)
            }
            val inList = buildInClause(chatIds)

            // 2. Fetch chats metadata
            val chatsReq = Request.Builder()
                .url("$rawUrl/rest/v1/chats?select=*&id=in.$inList")
                .get()
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .build()
            val (cStatus, cBody) = executeForString(chatsReq)
            if (cStatus !in 200..299) {
                throw parseSupabaseError(cStatus, cBody, "Unable to load chat details.")
            }
            val chatsArr = JSONArray(cBody)

            // 3. Fetch all members in those chats
            val allMembersReq = Request.Builder()
                .url("$rawUrl/rest/v1/chat_members?select=*&chat_id=in.$inList")
                .get()
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .build()
            val (amStatus, amBody) = executeForString(allMembersReq)
            val allMembersByChat = mutableMapOf<String, MutableList<ChatMember>>()
            val neededProfileIds = mutableSetOf<String>()
            if (amStatus in 200..299) {
                val amArr = JSONArray(amBody)
                for (i in 0 until amArr.length()) {
                    val m = parseChatMember(amArr.getJSONObject(i))
                    allMembersByChat.getOrPut(m.chatId) { mutableListOf() }.add(m)
                    neededProfileIds.add(m.userId)
                }
            }

            // 4. Fetch recent messages for those chats (for preview + unread counts)
            val msgsReq = Request.Builder()
                .url("$rawUrl/rest/v1/messages?select=*&chat_id=in.$inList&order=created_at.desc&limit=500")
                .get()
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .build()
            val (msgStatus, msgBody) = executeForString(msgsReq)
            val messagesByChat = mutableMapOf<String, MutableList<ChatMessage>>()
            if (msgStatus in 200..299) {
                val msgArr = JSONArray(msgBody)
                for (i in 0 until msgArr.length()) {
                    val msg = parseMessage(msgArr.getJSONObject(i))
                    messagesByChat.getOrPut(msg.chatId) { mutableListOf() }.add(msg)
                    neededProfileIds.add(msg.senderId)
                }
            }

            // 5. Hydrate missing profiles & batch-sign avatar paths in one pass (cached to prevent flicker)
            val missingIds = neededProfileIds.filter { !profileCache.containsKey(it) }
            if (missingIds.isNotEmpty()) {
                fetchProfilesByIds(missingIds)
            }
            val avatarPathsToSign = buildList {
                neededProfileIds.forEach { uid ->
                    val raw = profileCache[uid]?.avatarUrl
                    if (!raw.isNullOrBlank() && !raw.startsWith("https://")) add(raw)
                }
                for (i in 0 until chatsArr.length()) {
                    val rawChatAvatar = chatsArr.getJSONObject(i).optNullableString("avatar_url")
                    if (!rawChatAvatar.isNullOrBlank() && !rawChatAvatar.startsWith("https://")) add(rawChatAvatar)
                }
            }.distinct()
            val signedAvatars = if (avatarPathsToSign.isNotEmpty()) {
                runCatching { getSignedUrls(avatarPathsToSign) }.getOrDefault(emptyMap())
            } else emptyMap()
            signedAvatars.forEach { (path, signedUrl) ->
                profileCache.entries.forEach { entry ->
                    if (entry.value.avatarUrl == path) {
                        profileCache[entry.key] = entry.value.copy(avatarUrl = signedUrl)
                    }
                }
            }

            // 6. Assemble sorted summaries
            val summaries = buildList {
                for (i in 0 until chatsArr.length()) {
                    val chatObj = chatsArr.getJSONObject(i)
                    val chatId = chatObj.optString("id")
                    if (chatId.isBlank()) continue
                    val isGroup = chatObj.optBoolean("is_group", false)
                    val name = chatObj.optNullableString("name")
                    val rawAvatarUrl = chatObj.optNullableString("avatar_url")
                    val avatarUrl = when {
                        rawAvatarUrl.isNullOrBlank() -> null
                        rawAvatarUrl.startsWith("https://") -> rawAvatarUrl
                        else -> signedAvatars[rawAvatarUrl]
                    }
                    val createdAt = chatObj.optString("created_at")

                    val rawMembers = allMembersByChat[chatId].orEmpty()
                    val membersWithProfiles = rawMembers.map { m ->
                        m.copy(profile = profileCache[m.userId])
                    }
                    val otherMember = if (!isGroup) {
                        membersWithProfiles.firstOrNull { it.userId != currentUserId }?.profile
                    } else null

                    val myLastReadAt = myMemberByChat[chatId]?.lastReadAt
                    val myLastReadMs = parseIsoToMillis(myLastReadAt)
                    val chatMessages = messagesByChat[chatId].orEmpty()
                    val latestMessage = chatMessages.maxByOrNull { it.createdAtMillis }?.let {
                        it.copy(senderProfile = profileCache[it.senderId])
                    }
                    val unreadCount = chatMessages.count { msg ->
                        msg.senderId != currentUserId &&
                            (myLastReadMs == 0L || msg.createdAtMillis > myLastReadMs)
                    }

                    add(
                        ChatSummary(
                            id = chatId,
                            isGroup = isGroup,
                            name = name,
                            avatarUrl = avatarUrl,
                            createdAt = createdAt,
                            lastMessage = latestMessage,
                            unreadCount = unreadCount,
                            members = membersWithProfiles,
                            myLastReadAt = myLastReadAt,
                            otherMember = otherMember
                        )
                    )
                }
            }
            summaries.sortedByDescending { it.sortTimestampMillis }
        }

    private fun fetchProfilesByIds(ids: List<String>) {
        if (ids.isEmpty()) return
        val token = currentSession?.accessToken ?: return
        val inList = buildInClause(ids)
        val req = Request.Builder()
            .url("$rawUrl/rest/v1/profiles?select=*&id=in.$inList")
            .get()
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .build()
        val (status, body) = executeForString(req)
        if (status in 200..299) {
            val arr = runCatching { JSONArray(body) }.getOrNull() ?: return
            for (i in 0 until arr.length()) {
                val p = parseProfile(arr.getJSONObject(i))
                profileCache[p.id] = p
            }
        }
    }

    suspend fun createChatWithMembers(
        isGroup: Boolean,
        name: String?,
        memberIds: List<String>
    ): String = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val payload = JSONObject().apply {
            put("p_is_group", isGroup)
            if (isGroup && !name.isNullOrBlank()) {
                put("p_name", name.trim())
            } else {
                put("p_name", JSONObject.NULL)
            }
            put("p_member_ids", JSONArray(memberIds.distinct()))
        }
        val request = Request.Builder()
            .url("$rawUrl/rest/v1/rpc/create_chat_with_members")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .build()

        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Unable to create chat.")
        }
        extractChatIdFromRpcResponse(body)
            ?: throw SupabaseException("Chat created, but server did not return a chat ID.")
    }

    private fun extractChatIdFromRpcResponse(rawBody: String): String? {
        val trimmed = rawBody.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.removeSurrounding("\"").takeIf { it.isNotBlank() }
        }
        if (trimmed.startsWith("{")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            return obj.optNullableString("id")
                ?: obj.optNullableString("chat_id")
                ?: obj.optNullableString("create_chat_with_members")
        }
        if (trimmed.startsWith("[")) {
            val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
            if (arr.length() == 0) return null
            val first = arr.get(0)
            return when (first) {
                is String -> first.takeIf { it.isNotBlank() }
                is JSONObject -> first.optNullableString("id") ?: first.optNullableString("chat_id")
                else -> null
            }
        }
        return trimmed.takeIf { it.matches(Regex("[0-9a-fA-F-]{16,}")) }
    }

    suspend fun fetchChatMembers(chatId: String): List<ChatMember> = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val request = Request.Builder()
            .url("$rawUrl/rest/v1/chat_members?select=*&chat_id=eq.${urlEncode(chatId)}")
            .get()
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .build()
        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Unable to load members.")
        }
        val arr = JSONArray(body)
        val rawMembers = buildList {
            for (i in 0 until arr.length()) {
                add(parseChatMember(arr.getJSONObject(i)))
            }
        }
        val missingIds = rawMembers.map { it.userId }.filter { !profileCache.containsKey(it) }
        if (missingIds.isNotEmpty()) fetchProfilesByIds(missingIds)
        rawMembers.map { it.copy(profile = profileCache[it.userId]) }
    }

    suspend fun addMembersToChat(chatId: String, userIds: List<String>) =
        withContext(Dispatchers.IO) {
            if (userIds.isEmpty()) return@withContext
            val token = requireAccessToken()
            val payload = JSONArray().apply {
                userIds.distinct().forEach { uid ->
                    put(JSONObject().apply {
                        put("chat_id", chatId)
                        put("user_id", uid)
                    })
                }
            }
            val request = Request.Builder()
                .url("$rawUrl/rest/v1/chat_members?on_conflict=chat_id,user_id")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .header("Prefer", "resolution=ignore-duplicates,return=minimal")
                .header("Content-Type", "application/json")
                .build()
            val (status, body) = executeForString(request)
            if (status !in 200..299) {
                throw parseSupabaseError(status, body, "Unable to add member to group.")
            }
        }

    suspend fun markChatRead(chatId: String, userId: String) = withContext(Dispatchers.IO) {
        val token = currentSession?.accessToken ?: return@withContext
        val payload = JSONObject().apply {
            put("last_read_at", nowIsoUtc())
        }
        val request = Request.Builder()
            .url(
                "$rawUrl/rest/v1/chat_members?chat_id=eq.${urlEncode(chatId)}&user_id=eq.${urlEncode(userId)}"
            )
            .patch(payload.toString().toRequestBody(jsonMediaType))
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .header("Prefer", "return=minimal")
            .header("Content-Type", "application/json")
            .build()
        runCatching { executeForString(request) }
    }

    // -------------------------------------------------------------------------
    // Messages
    // -------------------------------------------------------------------------

    suspend fun fetchMessages(chatId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val request = Request.Builder()
            .url("$rawUrl/rest/v1/messages?select=*&chat_id=eq.${urlEncode(chatId)}&order=created_at.asc&limit=300")
            .get()
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .build()
        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Unable to load messages.")
        }
        val arr = JSONArray(body)
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                add(parseMessage(arr.getJSONObject(i)))
            }
        }
        val missingProfileIds = parsed.map { it.senderId }.distinct().filter { !profileCache.containsKey(it) }
        if (missingProfileIds.isNotEmpty()) fetchProfilesByIds(missingProfileIds)

        val mediaPaths = parsed.mapNotNull { it.mediaPath }.distinct()
        val signedUrls = if (mediaPaths.isNotEmpty()) {
            runCatching { getSignedUrls(mediaPaths) }.getOrDefault(emptyMap())
        } else emptyMap()

        parsed.map { msg ->
            msg.copy(
                senderProfile = profileCache[msg.senderId],
                signedMediaUrl = msg.mediaPath?.let { signedUrls[it] } ?: msg.signedMediaUrl
            )
        }
    }

    suspend fun sendTextMessage(chatId: String, senderId: String, text: String): ChatMessage {
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("sender_id", senderId)
            put("content", text.trim())
            put("message_type", MessageType.TEXT.wireValue)
        }
        return insertMessageResilient(payload, senderId)
    }

    suspend fun sendLocationMessage(
        chatId: String,
        senderId: String,
        pin: LocationPin
    ): ChatMessage {
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("sender_id", senderId)
            put("content", pin.toEncodedContent())
            put("message_type", MessageType.LOCATION.wireValue)
            put("latitude", pin.latitude)
            put("longitude", pin.longitude)
        }
        return insertMessageResilient(payload, senderId)
    }

    suspend fun uploadAndSendMediaMessage(
        chatId: String,
        senderId: String,
        filename: String,
        bytes: ByteArray,
        mimeType: String,
        messageType: MessageType,
        caption: String = "",
        durationMs: Long? = null,
        onProgress: (Float) -> Unit = {}
    ): ChatMessage {
        val storagePath = uploadMediaToPrivateBucket(
            chatId = chatId,
            filename = filename,
            bytes = bytes,
            mimeType = mimeType,
            onProgress = { fraction -> onProgress((fraction * 0.92f).coerceIn(0f, 0.92f)) }
        )
        onProgress(0.95f)
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("sender_id", senderId)
            put("content", caption.trim().ifEmpty {
                when (messageType) {
                    MessageType.IMAGE -> "Photo"
                    MessageType.VIDEO -> "Video"
                    MessageType.AUDIO -> "Voice note"
                    else -> ""
                }
            })
            put("message_type", messageType.wireValue)
            put("media_path", storagePath)
            if (durationMs != null && durationMs > 0L) {
                put("duration_ms", durationMs)
            }
        }
        val created = insertMessageResilient(payload, senderId)
        onProgress(0.98f)
        val signedUrl = runCatching { getSignedUrl(storagePath) }.getOrNull()
        onProgress(1f)
        return created.copy(
            mediaPath = storagePath,
            signedMediaUrl = signedUrl,
            durationMs = created.durationMs ?: durationMs,
            messageType = if (created.messageType == MessageType.TEXT) messageType else created.messageType
        )
    }

    private suspend fun insertMessageResilient(
        primaryPayload: JSONObject,
        senderId: String
    ): ChatMessage = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val payload = JSONObject(primaryPayload.toString())

        // Retry removing optional columns if PostgREST reports PGRST204 (column not in schema cache)
        repeat(4) {
            val request = Request.Builder()
                .url("$rawUrl/rest/v1/messages")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .header("Prefer", "return=representation")
                .header("Content-Type", "application/json")
                .build()

            val (status, body) = executeForString(request)
            if (status in 200..299) {
                val arr = runCatching { JSONArray(body) }.getOrNull()
                if (arr != null && arr.length() > 0) {
                    return@withContext parseMessage(arr.getJSONObject(0)).copy(
                        senderProfile = profileCache[senderId]
                    )
                }
                return@withContext parseMessage(payload).copy(
                    id = "local-${System.currentTimeMillis()}",
                    createdAt = nowIsoUtc(),
                    createdAtMillis = System.currentTimeMillis(),
                    senderProfile = profileCache[senderId]
                )
            }

            // Detect missing optional column name from PostgREST error message
            val missingColumn = extractMissingColumnName(body)
            if (missingColumn != null && missingColumn !in setOf("chat_id", "sender_id", "content") && payload.has(missingColumn)) {
                payload.remove(missingColumn)
            } else {
                throw parseSupabaseError(status, body, "Unable to send message.")
            }
        }
        throw SupabaseException("Unable to send message.")
    }

    private fun extractMissingColumnName(body: String): String? {
        val match = Regex("Could not find the '([a-zA-Z0-9_]+)' column").find(body)
        return match?.groupValues?.getOrNull(1)
    }

    // -------------------------------------------------------------------------
    // Private Storage Bucket: chat-media
    // -------------------------------------------------------------------------

    private suspend fun uploadMediaToPrivateBucket(
        chatId: String,
        filename: String,
        bytes: ByteArray,
        mimeType: String,
        onProgress: (Float) -> Unit = {}
    ): String = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val safeChatId = sanitizePathSegment(chatId)
        val safeFilename = sanitizePathSegment(filename)
        val objectPath = "$safeChatId/$safeFilename"

        val bodyWithProgress = ProgressByteArrayRequestBody(
            bytes = bytes,
            contentType = mimeType.toMediaType(),
            onProgress = onProgress
        )

        val request = Request.Builder()
            .url("$rawUrl/storage/v1/object/$MEDIA_BUCKET/$objectPath")
            .post(bodyWithProgress)
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .header("x-upsert", "false")
            .header("Content-Type", mimeType)
            .build()

        val (status, body) = executeCancellableForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Media upload failed.")
        }
        objectPath
    }

    private suspend fun executeCancellableForString(request: Request): Pair<Int, String> =
        suspendCancellableCoroutine { cont ->
            val call = httpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val text = runCatching { res.body?.string().orEmpty() }.getOrDefault("")
                        if (cont.isActive) cont.resume(res.code to text)
                    }
                }
            })
        }

    private class ProgressByteArrayRequestBody(
        private val bytes: ByteArray,
        private val contentType: MediaType,
        private val onProgress: (Float) -> Unit
    ) : RequestBody() {
        override fun contentType(): MediaType = contentType
        override fun contentLength(): Long = bytes.size.toLong()

        override fun writeTo(sink: BufferedSink) {
            val total = bytes.size.coerceAtLeast(1)
            val chunkSize = 16 * 1024
            var offset = 0
            var lastReportedPercent = -1
            while (offset < bytes.size) {
                val count = minOf(chunkSize, bytes.size - offset)
                sink.write(bytes, offset, count)
                offset += count
                val pct = ((offset.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
                if (pct == 100 || pct - lastReportedPercent >= 3) {
                    lastReportedPercent = pct
                    onProgress(offset.toFloat() / total.toFloat())
                }
            }
        }
    }

    suspend fun getSignedUrl(objectPath: String, expiresInSec: Int = 3600): String =
        withContext(Dispatchers.IO) {
            val cleanPath = validateObjectPath(objectPath)
            val now = System.currentTimeMillis()
            signedUrlCache[cleanPath]?.takeIf { it.expiresAtMs > now }?.let { return@withContext it.url }

            val token = requireAccessToken()
            val payload = JSONObject().apply { put("expiresIn", expiresInSec) }
            val request = Request.Builder()
                .url("$rawUrl/storage/v1/object/sign/$MEDIA_BUCKET/$cleanPath")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .build()

            val (status, body) = executeForString(request)
            if (status !in 200..299) {
                throw parseSupabaseError(status, body, "Unable to sign media URL.")
            }
            val obj = JSONObject(body)
            val rel = obj.optString("signedURL").ifBlank { obj.optString("signedUrl") }
            val absolute = toAbsoluteStorageUrl(rel)
            signedUrlCache[cleanPath] = CachedSignedUrl(
                url = absolute,
                expiresAtMs = now + (expiresInSec - 300).coerceAtLeast(60) * 1000L
            )
            absolute
        }

    suspend fun getSignedUrls(objectPaths: List<String>, expiresInSec: Int = 3600): Map<String, String> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val result = mutableMapOf<String, String>()
            val toFetch = mutableListOf<String>()

            objectPaths.distinct().forEach { path ->
                val clean = runCatching { validateObjectPath(path) }.getOrNull() ?: return@forEach
                val cached = signedUrlCache[clean]
                if (cached != null && cached.expiresAtMs > now) {
                    result[path] = cached.url
                } else {
                    toFetch.add(clean)
                }
            }

            if (toFetch.isEmpty()) return@withContext result

            val token = requireAccessToken()
            val payload = JSONObject().apply {
                put("expiresIn", expiresInSec)
                put("paths", JSONArray(toFetch))
            }
            val request = Request.Builder()
                .url("$rawUrl/storage/v1/object/sign/$MEDIA_BUCKET")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .build()

            val (status, body) = executeForString(request)
            if (status in 200..299) {
                val arr = runCatching { JSONArray(body) }.getOrNull()
                if (arr != null) {
                    val expiry = now + (expiresInSec - 300).coerceAtLeast(60) * 1000L
                    for (i in 0 until arr.length()) {
                        val item = arr.getJSONObject(i)
                        val p = item.optString("path")
                        val rel = item.optString("signedURL").ifBlank { item.optString("signedUrl") }
                        if (p.isNotBlank() && rel.isNotBlank()) {
                            val abs = toAbsoluteStorageUrl(rel)
                            signedUrlCache[p] = CachedSignedUrl(abs, expiry)
                            result[p] = abs
                        }
                    }
                }
            }
            result
        }

    private fun toAbsoluteStorageUrl(signedRel: String): String {
        return when {
            signedRel.startsWith("https://") -> signedRel
            signedRel.startsWith("/storage/v1/") -> "$rawUrl$signedRel"
            signedRel.startsWith("/") -> "$rawUrl/storage/v1$signedRel"
            else -> "$rawUrl/storage/v1/$signedRel"
        }
    }

    // -------------------------------------------------------------------------
    // Calls Signaling (Supabase `calls` table)
    // -------------------------------------------------------------------------

    suspend fun createCall(
        chatId: String,
        callerId: String,
        callType: CallType
    ): CallRecord = withContext(Dispatchers.IO) {
        val token = requireAccessToken()
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("caller_id", callerId)
            put("call_type", callType.wireValue)
            put("status", "ringing")
        }
        val request = Request.Builder()
            .url("$rawUrl/rest/v1/calls")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .header("Prefer", "return=representation")
            .header("Content-Type", "application/json")
            .build()

        val (status, body) = executeForString(request)
        if (status !in 200..299) {
            throw parseSupabaseError(status, body, "Unable to start call.")
        }
        val arr = runCatching { JSONArray(body) }.getOrNull()
        if (arr != null && arr.length() > 0) {
            return@withContext parseCallRecord(arr.getJSONObject(0))
        }
        CallRecord(
            id = "local-call-${System.currentTimeMillis()}",
            chatId = chatId,
            callerId = callerId,
            callType = callType,
            status = "ringing",
            createdAt = nowIsoUtc(),
            createdAtMillis = System.currentTimeMillis(),
            callerProfile = profileCache[callerId]
        )
    }

    suspend fun updateCallStatus(callId: String, statusValue: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!isConfigured || callId.isBlank() || callId.startsWith("local-call-")) {
                return@withContext false
            }
            val token = runCatching { requireAccessToken() }.getOrNull() ?: return@withContext false
            val payload = JSONObject().apply { put("status", statusValue) }
            val request = Request.Builder()
                .url("$rawUrl/rest/v1/calls?id=eq.${urlEncode(callId)}")
                .patch(payload.toString().toRequestBody(jsonMediaType))
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer $token")
                .header("Prefer", "return=minimal")
                .header("Content-Type", "application/json")
                .build()
            val (status, _) = runCatching { executeForString(request) }.getOrDefault(0 to "")
            status in 200..299
        }

    suspend fun fetchActiveRingingCall(
        currentUserId: String,
        chatIds: List<String>
    ): CallRecord? = withContext(Dispatchers.IO) {
        if (!isConfigured || chatIds.isEmpty()) return@withContext null
        val token = runCatching { requireAccessToken() }.getOrNull() ?: return@withContext null
        val inList = buildInClause(chatIds)
        val request = Request.Builder()
            .url(
                "$rawUrl/rest/v1/calls?select=*&chat_id=in.$inList&status=eq.ringing" +
                    "&caller_id=neq.${urlEncode(currentUserId)}&order=created_at.desc&limit=1"
            )
            .get()
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $token")
            .build()
        val (status, body) = runCatching { executeForString(request) }.getOrDefault(0 to "")
        if (status !in 200..299) return@withContext null
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return@withContext null
        if (arr.length() == 0) return@withContext null
        val record = parseCallRecord(arr.getJSONObject(0))
        // Ignore stale ringing calls older than 90 seconds
        val ageMs = System.currentTimeMillis() - record.createdAtMillis
        if (record.createdAtMillis > 0L && ageMs > 90_000L) return@withContext null
        val callerProfile = profileCache[record.callerId]
            ?: runCatching { fetchProfileById(record.callerId) }.getOrNull()
        record.copy(callerProfile = callerProfile)
    }

    suspend fun getCachedOrFetchProfile(userId: String): Profile? {
        return profileCache[userId] ?: runCatching { fetchProfileById(userId) }.getOrNull()
    }

    private fun parseCallRecord(obj: JSONObject): CallRecord {
        val createdAt = obj.optString("created_at").ifBlank { nowIsoUtc() }
        val callerId = obj.optString("caller_id")
        return CallRecord(
            id = obj.optString("id"),
            chatId = obj.optString("chat_id"),
            callerId = callerId,
            callType = CallType.fromWire(obj.optNullableString("call_type")),
            status = obj.optString("status").ifBlank { "ringing" },
            createdAt = createdAt,
            createdAtMillis = parseIsoToMillis(createdAt).let {
                if (it > 0L) it else System.currentTimeMillis()
            },
            callerProfile = profileCache[callerId]
        )
    }

    // -------------------------------------------------------------------------
    // Supabase Realtime WebSocket
    // -------------------------------------------------------------------------

    fun observeRealtimeEvents(): Flow<RealtimeEvent> = callbackFlow {
        if (!isConfigured) {
            close()
            return@callbackFlow
        }
        val token = currentSession?.accessToken ?: run {
            close()
            return@callbackFlow
        }
        val wsUrl = rawUrl.replaceFirst("https://", "wss://") +
            "/realtime/v1/websocket?apikey=${urlEncode(publishableKey)}&vsn=1.0.0"

        val req = Request.Builder().url(wsUrl).build()
        var refCounter = 1

        val ws: WebSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val joinMessages = JSONObject().apply {
                    put("topic", "realtime:public:relay")
                    put("event", "phx_join")
                    put("payload", JSONObject().apply {
                        put("config", JSONObject().apply {
                            put("postgres_changes", JSONArray().apply {
                                put(JSONObject().apply {
                                    put("event", "*")
                                    put("schema", "public")
                                    put("table", "messages")
                                })
                                put(JSONObject().apply {
                                    put("event", "*")
                                    put("schema", "public")
                                    put("table", "chat_members")
                                })
                                put(JSONObject().apply {
                                    put("event", "*")
                                    put("schema", "public")
                                    put("table", "calls")
                                })
                            })
                        })
                        put("access_token", token)
                    })
                    put("ref", (refCounter++).toString())
                }
                webSocket.send(joinMessages.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                val event = obj.optString("event")
                if (event != "postgres_changes" && event != "INSERT" && event != "UPDATE") return

                val payload = obj.optJSONObject("payload")
                val dataObj = payload?.optJSONObject("data")
                val table = dataObj?.optString("table")?.takeIf { it.isNotBlank() }
                    ?: payload?.optString("table").orEmpty()
                val changeType = dataObj?.optString("type")?.takeIf { it.isNotBlank() }
                    ?: payload?.optString("eventType")?.takeIf { it.isNotBlank() }
                    ?: event

                if (table.equals("calls", ignoreCase = true)) {
                    val recordJson = dataObj?.optJSONObject("record")
                        ?: payload?.optJSONObject("record")
                        ?: payload?.optJSONObject("new")
                    if (recordJson != null) {
                        trySend(RealtimeEvent.CallChanged(changeType, parseCallRecord(recordJson)))
                        return
                    }
                }
                trySend(RealtimeEvent.DataChanged)
            }
        })

        val heartbeatJob = launch(Dispatchers.IO) {
            while (isActive) {
                delay(25_000L)
                val hb = JSONObject().apply {
                    put("topic", "phoenix")
                    put("event", "heartbeat")
                    put("payload", JSONObject())
                    put("ref", (refCounter++).toString())
                }
                ws.send(hb.toString())
            }
        }

        awaitClose {
            heartbeatJob.cancel()
            runCatching { ws.close(1000, "closed") }
        }
    }

    // -------------------------------------------------------------------------
    // Parsing & Helpers
    // -------------------------------------------------------------------------

    private fun parseAuthSession(
        obj: JSONObject,
        fallbackDisplayName: String = "",
        fallbackUsername: String = ""
    ): AuthSession {
        val accessToken = obj.optString("access_token")
        val refreshToken = obj.optString("refresh_token")
        val expiresIn = obj.optLong("expires_in", 3600L)
        val expiresAt = obj.optLong("expires_at", (System.currentTimeMillis() / 1000L) + expiresIn)
        val userObj = obj.optJSONObject("user") ?: JSONObject()
        val metadata = userObj.optJSONObject("user_metadata") ?: JSONObject()
        val id = userObj.optString("id")
        val emailLocal = userObj.optString("email").substringBefore("@")
        val username = metadata.optString("username")
            .ifBlank { fallbackUsername }
            .ifBlank { normalizeUsername(emailLocal) }
        val displayName = metadata.optString("display_name")
            .ifBlank { metadata.optString("full_name") }
            .ifBlank { fallbackDisplayName }
            .ifBlank { username.ifBlank { "Member" } }

        return AuthSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtEpochSec = expiresAt,
            user = AuthUser(
                id = id,
                displayName = displayName,
                username = username
            )
        )
    }

    private fun parseProfile(obj: JSONObject): Profile {
        val username = obj.optString("username").ifBlank { obj.optString("handle") }
        val displayName = obj.optString("display_name")
            .ifBlank { obj.optString("full_name") }
            .ifBlank { username }
            .ifBlank { "Member" }
        return Profile(
            id = obj.optString("id"),
            displayName = displayName,
            username = username,
            avatarUrl = obj.optNullableString("avatar_url")
        )
    }

    private fun parseChatMember(obj: JSONObject): ChatMember {
        return ChatMember(
            chatId = obj.optString("chat_id"),
            userId = obj.optString("user_id"),
            role = obj.optString("role").ifBlank { "member" },
            lastReadAt = obj.optNullableString("last_read_at")
        )
    }

    private fun parseMessage(obj: JSONObject): ChatMessage {
        val rawContent = obj.optNullableString("content")
            ?: obj.optNullableString("body")
            ?: obj.optNullableString("text")
            ?: ""
        val rawType = obj.optNullableString("message_type") ?: obj.optNullableString("type")
        val mediaPath = obj.optNullableString("media_path")
            ?: obj.optNullableString("storage_path")
            ?: obj.optNullableString("file_path")
        val mediaUrl = obj.optNullableString("media_url")
        val latCol = if (obj.has("latitude") && !obj.isNull("latitude")) obj.optDouble("latitude") else null
        val lngCol = if (obj.has("longitude") && !obj.isNull("longitude")) obj.optDouble("longitude") else null
        val locationPin = LocationPin.parse(rawContent, latCol, lngCol)
        val inferredType = when {
            locationPin != null -> MessageType.LOCATION
            !rawType.isNullOrBlank() -> MessageType.fromWire(rawType)
            mediaPath != null -> inferTypeFromPath(mediaPath)
            else -> MessageType.TEXT
        }
        val durationMs = when {
            obj.has("duration_ms") && !obj.isNull("duration_ms") -> obj.optLong("duration_ms")
            obj.has("duration") && !obj.isNull("duration") -> obj.optLong("duration") * 1000L
            else -> null
        }
        val createdAt = obj.optString("created_at")
        return ChatMessage(
            id = obj.optString("id"),
            chatId = obj.optString("chat_id"),
            senderId = obj.optString("sender_id"),
            content = rawContent,
            messageType = inferredType,
            mediaPath = mediaPath,
            signedMediaUrl = mediaUrl,
            locationPin = locationPin,
            durationMs = durationMs,
            createdAt = createdAt,
            createdAtMillis = parseIsoToMillis(createdAt).let { if (it > 0L) it else System.currentTimeMillis() }
        )
    }

    private fun inferTypeFromPath(path: String): MessageType {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") ->
                MessageType.IMAGE
            lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".webm") || lower.endsWith(".mkv") ->
                MessageType.VIDEO
            lower.endsWith(".m4a") || lower.endsWith(".mp3") || lower.endsWith(".aac") || lower.endsWith(".ogg") || lower.endsWith(".wav") ->
                MessageType.AUDIO
            else -> MessageType.IMAGE
        }
    }

    private fun ensureConfigured() {
        if (!isConfigured) {
            throw SupabaseException(
                "Supabase is not configured yet. Set VITE_SUPABASE_URL and VITE_SUPABASE_PUBLISHABLE_KEY in the AI Studio Secrets panel."
            )
        }
    }

    private suspend fun requireAccessToken(): String {
        ensureConfigured()
        val session = ensureValidSession()
            ?: throw SupabaseException("Please sign in to continue.", statusCode = 401)
        return session.accessToken
    }

    private fun executeForString(request: Request): Pair<Int, String> {
        httpClient.newCall(request).execute().use { response ->
            return response.code to (response.body?.string().orEmpty())
        }
    }

    private fun parseSupabaseError(status: Int, body: String, fallback: String): SupabaseException {
        val obj = runCatching { JSONObject(body) }.getOrNull()
        val msg = obj?.optNullableString("msg")
            ?: obj?.optNullableString("message")
            ?: obj?.optNullableString("error_description")
            ?: obj?.optNullableString("error")
            ?: fallback
        val code = obj?.optNullableString("code")
        val friendly = when {
            code.equals("email_address_invalid", ignoreCase = true) ||
                msg.contains("is invalid", ignoreCase = true) && msg.contains("email", ignoreCase = true) ->
                "Your Supabase project blocked internal username-only sign-up because it requires a verified mail domain. Sign in with a real email + password or configure a custom domain in Supabase Auth."
            msg.contains("invalid login credentials", ignoreCase = true) ->
                "Incorrect @username or password."
            msg.contains("user already registered", ignoreCase = true) ->
                "That @username is already taken. Try signing in instead."
            msg.contains("email not confirmed", ignoreCase = true) ->
                "Turn off 'Confirm email' in Supabase → Authentication → Providers → Email for instant username login."
            code == "23505" && msg.contains("username", ignoreCase = true) ->
                "That @username is already taken. Try another one."
            status == 401 -> msg.ifBlank { "Authentication expired. Please sign in again." }
            else -> msg.ifBlank { fallback }
        }
        return SupabaseException(friendly, status, code)
    }

    private fun buildInClause(values: List<String>): String {
        val encoded = values.joinToString(",") { urlEncode(it) }
        return "($encoded)"
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, Charsets.UTF_8.name())
    }

    private fun sanitizePathSegment(segment: String): String {
        val clean = segment.trim()
        require(clean.isNotEmpty() && !clean.contains("..") && !clean.contains("/") && !clean.contains("\\")) {
            "Invalid storage path segment."
        }
        return clean.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun validateObjectPath(path: String): String {
        val parts = path.trim().trimStart('/').split("/")
        require(parts.size in 2..3) { "Invalid media path format." }
        return parts.joinToString("/") { sanitizePathSegment(it) }
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() && it != "null" }
    }

    companion object {
        const val MEDIA_BUCKET = "chat-media"

        fun normalizeUsername(raw: String): String {
            return raw.trim()
                .removePrefix("@")
                .lowercase()
                .replace(Regex("[^a-z0-9_]"), "")
                .take(24)
        }

        private fun usernameToInternalEmail(normalizedUsername: String): String {
            return "$normalizedUsername@gmail.com"
        }
    }
}
