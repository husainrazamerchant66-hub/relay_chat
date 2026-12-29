package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.calls.ZegoCallActivity
import com.example.calls.ZegoConfig
import com.example.data.AppScreen
import com.example.data.AudioPlaybackState
import com.example.data.AuthSession
import com.example.data.CallRecord
import com.example.data.CallType
import com.example.data.ChatFilter
import com.example.data.ChatMember
import com.example.data.ChatMessage
import com.example.data.ChatSummary
import com.example.data.LocationPin
import com.example.data.MessageType
import com.example.data.Profile
import com.example.data.RealtimeEvent
import com.example.data.SecureSessionStore
import com.example.data.SupabaseClient
import com.example.data.VoiceNotePlayer
import com.example.data.compressAvatarImage
import com.example.data.isVideoUri
import com.example.data.nowIsoUtc
import com.example.data.readMediaFromUri
import com.example.notifications.NotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class ChatUiState(
    val isSupabaseConfigured: Boolean = false,
    val session: AuthSession? = null,
    val isAuthBusy: Boolean = false,
    val authError: String? = null,
    val authInfo: String? = null,
    val currentScreen: AppScreen = AppScreen.ChatList,
    val chats: List<ChatSummary> = emptyList(),
    val isLoadingChats: Boolean = false,
    val chatSearchQuery: String = "",
    val selectedFilter: ChatFilter = ChatFilter.ALL,
    val messagesByChat: Map<String, List<ChatMessage>> = emptyMap(),
    val isLoadingMessages: Boolean = false,
    val isUploadingMedia: Boolean = false,
    val isSendingMessage: Boolean = false,
    val directoryProfiles: List<Profile> = emptyList(),
    val isLoadingProfiles: Boolean = false,
    val groupMembers: List<ChatMember> = emptyList(),
    val isLoadingMembers: Boolean = false,
    val isCreatingChat: Boolean = false,
    val isAddingMember: Boolean = false,
    val errorBanner: String? = null,
    val infoBanner: String? = null,
    val showNewChatSheet: Boolean = false,
    val audioPlayback: AudioPlaybackState = AudioPlaybackState(),
    val incomingCall: CallRecord? = null,
    val isStartingCall: Boolean = false,
    val isUploadingAvatar: Boolean = false,
    val isUpdatingPassword: Boolean = false,
    val passwordSuccessMessage: String? = null,
    val passwordErrorMessage: String? = null
) {
    val activeChat: ChatSummary?
        get() {
            val id = when (val s = currentScreen) {
                is AppScreen.Conversation -> s.chatId
                is AppScreen.GroupInfo -> s.chatId
                else -> null
            } ?: return null
            return chats.firstOrNull { it.id == id }
        }

    val filteredChats: List<ChatSummary>
        get() {
            val q = chatSearchQuery.trim().lowercase()
            return chats.filter { chat ->
                val matchesFilter = when (selectedFilter) {
                    ChatFilter.ALL -> true
                    ChatFilter.UNREAD -> chat.unreadCount > 0
                    ChatFilter.DIRECT -> !chat.isGroup
                    ChatFilter.GROUPS -> chat.isGroup
                }
                val matchesQuery = if (q.isEmpty()) true else {
                    chat.displayTitle().lowercase().contains(q) ||
                        chat.otherMember?.username?.lowercase()?.contains(q) == true ||
                        chat.lastMessage?.content?.lowercase()?.contains(q) == true
                }
                matchesFilter && matchesQuery
            }
        }
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val sessionStore = SecureSessionStore(application.applicationContext)
    private val supabase = SupabaseClient(sessionStore)
    private val voicePlayer = VoiceNotePlayer()

    private val _uiState = MutableStateFlow(
        ChatUiState(
            isSupabaseConfigured = supabase.isConfigured,
            session = supabase.currentSession
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var realtimeJob: Job? = null
    private var pollingJob: Job? = null
    private var audioPollJob: Job? = null
    private val activeUploadJobs = mutableMapOf<String, Job>()
    private val activeTempFiles = mutableMapOf<String, File>()
    private val dismissedCallIds = mutableSetOf<String>()
    private var pendingNotificationChatId: String? = null

    init {
        viewModelScope.launch {
            voicePlayer.state.collect { audio ->
                _uiState.update { it.copy(audioPlayback = audio) }
                if (audio.isPlaying) {
                    startAudioPoll()
                } else {
                    audioPollJob?.cancel()
                }
            }
        }

        if (supabase.currentSession != null && supabase.isConfigured) {
            bootstrapAuthenticatedSession()
        }
    }

    private fun bootstrapAuthenticatedSession() {
        viewModelScope.launch {
            val valid = supabase.ensureValidSession()
            _uiState.update { it.copy(session = valid) }
            if (valid != null) {
                refreshChats(showSpinner = true)
                refreshCurrentUserAvatar(valid.user.id)
                startRealtimeSync()
                syncFcmToken()
                consumePendingNotificationChat()
            }
        }
    }

    private fun refreshCurrentUserAvatar(userId: String) {
        viewModelScope.launch {
            val resolvedUrl = supabase.refreshCurrentUserProfileAvatar(userId)
            _uiState.update { state ->
                val session = state.session ?: return@update state
                if (session.user.id != userId || session.user.avatarUrl == resolvedUrl) state
                else state.copy(session = session.copy(user = session.user.copy(avatarUrl = resolvedUrl)))
            }
        }
    }

    fun syncFcmToken() {
        val userId = _uiState.value.session?.user?.id ?: return
        viewModelScope.launch {
            val token = NotificationHelper.fetchFcmTokenOrNull(getApplication()) ?: return@launch
            supabase.updateFcmToken(userId, token)
        }
    }

    fun handleNotificationChatIntent(chatId: String?) {
        val target = chatId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (_uiState.value.session != null) {
            pendingNotificationChatId = null
            openChat(target)
            if (_uiState.value.chats.none { it.id == target }) {
                refreshChats(showSpinner = false)
            }
        } else {
            pendingNotificationChatId = target
        }
    }

    private fun consumePendingNotificationChat() {
        val target = pendingNotificationChatId ?: return
        pendingNotificationChatId = null
        openChat(target)
    }

    private fun startRealtimeSync() {
        realtimeJob?.cancel()
        pollingJob?.cancel()

        realtimeJob = viewModelScope.launch {
            runCatching {
                supabase.observeRealtimeEvents().collect { event ->
                    when (event) {
                        is RealtimeEvent.CallChanged -> handleCallEvent(event.call)
                        RealtimeEvent.DataChanged -> onRemoteChangeDetected()
                    }
                }
            }
        }

        // Foreground fallback poll every 6s in case Realtime isn't enabled on user's tables
        pollingJob = viewModelScope.launch {
            while (isActive) {
                delay(6_000L)
                val userId = _uiState.value.session?.user?.id
                if (userId != null) {
                    refreshChats(showSpinner = false)
                    val openChatId = (_uiState.value.currentScreen as? AppScreen.Conversation)?.chatId
                    if (openChatId != null) {
                        refreshMessages(openChatId, showSpinner = false, markRead = true)
                    }
                    val chatIds = _uiState.value.chats.map { it.id }
                    if (chatIds.isNotEmpty()) {
                        val ringing = supabase.fetchActiveRingingCall(userId, chatIds)
                        if (ringing != null) {
                            handleCallEvent(ringing)
                        } else if (_uiState.value.incomingCall != null) {
                            _uiState.update { it.copy(incomingCall = null) }
                        }
                    }
                }
            }
        }
    }

    private fun handleCallEvent(call: CallRecord) {
        val currentUserId = _uiState.value.session?.user?.id ?: return
        if (call.callerId == currentUserId) return

        val normalizedStatus = call.status.lowercase().trim()
        if (normalizedStatus != "ringing") {
            if (_uiState.value.incomingCall?.id == call.id) {
                _uiState.update { it.copy(incomingCall = null) }
            }
            return
        }

        if (call.id in dismissedCallIds) return
        val ageMs = System.currentTimeMillis() - call.createdAtMillis
        if (call.createdAtMillis > 0L && ageMs > 90_000L) return

        viewModelScope.launch {
            val chat = _uiState.value.chats.firstOrNull { it.id == call.chatId }
            val callerProfile = call.callerProfile ?: supabase.getCachedOrFetchProfile(call.callerId)
            val enriched = call.copy(
                callerProfile = callerProfile,
                chatTitle = chat?.displayTitle(),
                isGroup = chat?.isGroup == true
            )
            _uiState.update { state ->
                if (enriched.id in dismissedCallIds) state else state.copy(incomingCall = enriched)
            }
        }
    }

    fun reportCallError(error: Throwable) {
        val details = "${error::class.java.simpleName}: ${error.message ?: "Unable to open call screen."}"
        _uiState.update { it.copy(isStartingCall = false, errorBanner = details) }
    }

    fun startCall(
        chat: ChatSummary,
        callType: CallType,
        onLaunchIntent: (Intent) -> Unit
    ) {
        val user = _uiState.value.session?.user ?: return
        if (!ZegoConfig.isConfigured) {
            _uiState.update {
                it.copy(errorBanner = "Set ZEGO_APP_ID and ZEGO_APP_SIGN in the AI Studio Secrets panel, then rebuild.")
            }
            return
        }
        val sanitizedCallId = ZegoConfig.sanitizeId(chat.id)
        val sanitizedUserId = ZegoConfig.sanitizeId(user.id)
        if (sanitizedCallId.isEmpty() || sanitizedUserId.isEmpty()) {
            _uiState.update {
                it.copy(errorBanner = "Invalid chat or profile ID for calling.")
            }
            return
        }
        if (_uiState.value.isStartingCall) return

        viewModelScope.launch {
            _uiState.update { it.copy(isStartingCall = true, errorBanner = null) }
            val createdCall = runCatching {
                supabase.createCall(chat.id, user.id, callType)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isStartingCall = false,
                        errorBanner = err.message ?: "Unable to start call."
                    )
                }
            }.getOrNull() ?: return@launch

            dismissedCallIds.add(createdCall.id)
            _uiState.update { it.copy(isStartingCall = false) }
            try {
                val intent = ZegoCallActivity.createIntent(
                    context = getApplication(),
                    callRecordId = createdCall.id,
                    chatId = sanitizedCallId,
                    userId = sanitizedUserId,
                    userName = user.displayName.trim().ifBlank { user.safeHandle.ifBlank { "Relay User" } },
                    callType = callType,
                    isGroup = chat.isGroup,
                    isCaller = true
                )
                onLaunchIntent(intent)
            } catch (t: Throwable) {
                reportCallError(t)
            }
        }
    }

    fun acceptIncomingCall(call: CallRecord, onLaunchIntent: (Intent) -> Boolean) {
        val user = _uiState.value.session?.user ?: return
        dismissedCallIds.add(call.id)
        _uiState.update { it.copy(incomingCall = null) }

        if (!ZegoConfig.isConfigured) {
            _uiState.update {
                it.copy(errorBanner = "Set ZEGO_APP_ID and ZEGO_APP_SIGN in the AI Studio Secrets panel, then rebuild.")
            }
            return
        }
        val sanitizedCallId = ZegoConfig.sanitizeId(call.chatId)
        val sanitizedUserId = ZegoConfig.sanitizeId(user.id)
        if (sanitizedCallId.isEmpty() || sanitizedUserId.isEmpty()) {
            _uiState.update {
                it.copy(errorBanner = "Invalid chat or profile ID for calling.")
            }
            return
        }

        try {
            val intent = ZegoCallActivity.createIntent(
                context = getApplication(),
                callRecordId = call.id,
                chatId = sanitizedCallId,
                userId = sanitizedUserId,
                userName = user.displayName.trim().ifBlank { user.safeHandle.ifBlank { "Relay User" } },
                callType = call.callType,
                isGroup = call.isGroup,
                isCaller = false
            )
            if (onLaunchIntent(intent)) {
                viewModelScope.launch {
                    runCatching { supabase.updateCallStatus(call.id, "accepted") }
                }
            }
        } catch (t: Throwable) {
            reportCallError(t)
        }
    }

    fun declineIncomingCall(call: CallRecord) {
        dismissedCallIds.add(call.id)
        _uiState.update { it.copy(incomingCall = null) }
        viewModelScope.launch {
            runCatching { supabase.updateCallStatus(call.id, "declined") }
        }
    }

    private fun stopRealtimeSync() {
        realtimeJob?.cancel()
        pollingJob?.cancel()
        realtimeJob = null
        pollingJob = null
    }

    private fun onRemoteChangeDetected() {
        viewModelScope.launch {
            refreshChats(showSpinner = false)
            val openChatId = (_uiState.value.currentScreen as? AppScreen.Conversation)?.chatId
            if (openChatId != null) {
                refreshMessages(openChatId, showSpinner = false, markRead = true)
            }
        }
    }

    private fun startAudioPoll() {
        if (audioPollJob?.isActive == true) return
        audioPollJob = viewModelScope.launch {
            while (isActive) {
                voicePlayer.pollPosition()
                delay(150L)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Auth Actions (Username + Password)
    // -------------------------------------------------------------------------

    fun signIn(
        username: String,
        password: String,
        onSuccess: (String, String) -> Unit = { _, _ -> }
    ) {
        val cleanUsername = SupabaseClient.normalizeUsername(username)
        when {
            cleanUsername.length < 3 -> {
                _uiState.update {
                    it.copy(authError = "Enter your @username (at least 3 characters).")
                }
                return
            }
            password.isEmpty() -> {
                _uiState.update { it.copy(authError = "Enter your password.") }
                return
            }
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isAuthBusy = true, authError = null, authInfo = null) }
            runCatching {
                supabase.signInWithUsername(cleanUsername, password)
            }.onSuccess { session ->
                _uiState.update {
                    it.copy(
                        isAuthBusy = false,
                        session = session,
                        currentScreen = AppScreen.ChatList
                    )
                }
                onSuccess(cleanUsername, password)
                refreshChats(showSpinner = true)
                startRealtimeSync()
                syncFcmToken()
                consumePendingNotificationChat()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isAuthBusy = false,
                        authError = err.message ?: "Incorrect @username or password."
                    )
                }
            }
        }
    }

    fun signUp(
        displayName: String,
        username: String,
        password: String,
        onSuccess: (String, String) -> Unit = { _, _ -> }
    ) {
        val cleanName = displayName.trim()
        val cleanUsername = SupabaseClient.normalizeUsername(username)
        when {
            cleanName.isEmpty() -> {
                _uiState.update { it.copy(authError = "Please enter your display name.") }
                return
            }
            cleanUsername.length < 3 -> {
                _uiState.update {
                    it.copy(authError = "Username must be at least 3 letters, numbers, or underscores.")
                }
                return
            }
            password.length < 6 -> {
                _uiState.update { it.copy(authError = "Password must be at least 6 characters.") }
                return
            }
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isAuthBusy = true, authError = null, authInfo = null) }
            runCatching {
                supabase.signUpWithUsername(cleanUsername, password, cleanName)
            }.onSuccess { result ->
                if (result.requiresEmailConfirmation || result.session == null) {
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            authError = "Turn off 'Confirm email' in Supabase → Authentication → Providers → Email for instant username sign-up."
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            session = result.session,
                            currentScreen = AppScreen.ChatList
                        )
                    }
                    onSuccess(cleanUsername, password)
                    refreshChats(showSpinner = true)
                    startRealtimeSync()
                    syncFcmToken()
                    consumePendingNotificationChat()
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isAuthBusy = false,
                        authError = err.message ?: "Unable to create account."
                    )
                }
            }
        }
    }

    fun clearAuthMessages() {
        _uiState.update { it.copy(authError = null, authInfo = null) }
    }

    fun signOut() {
        val userId = _uiState.value.session?.user?.id
        NotificationHelper.activeChatId = null
        pendingNotificationChatId = null
        dismissedCallIds.clear()
        voicePlayer.release()
        stopRealtimeSync()
        viewModelScope.launch {
            if (!userId.isNullOrBlank()) {
                runCatching { supabase.updateFcmToken(userId, null) }
            }
            supabase.signOut()
            _uiState.update {
                ChatUiState(
                    isSupabaseConfigured = supabase.isConfigured,
                    session = null
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Navigation & Filters
    // -------------------------------------------------------------------------

    fun updateChatSearch(query: String) {
        _uiState.update { it.copy(chatSearchQuery = query) }
    }

    fun selectFilter(filter: ChatFilter) {
        _uiState.update { it.copy(selectedFilter = filter) }
    }

    fun openNewChatSheet() {
        _uiState.update { it.copy(showNewChatSheet = true, errorBanner = null) }
        loadDirectoryProfiles()
    }

    fun dismissNewChatSheet() {
        _uiState.update { it.copy(showNewChatSheet = false) }
    }

    fun openChat(chatId: String) {
        NotificationHelper.activeChatId = chatId
        _uiState.update { state ->
            val updatedChats = state.chats.map {
                if (it.id == chatId) it.copy(unreadCount = 0) else it
            }
            state.copy(
                currentScreen = AppScreen.Conversation(chatId),
                chats = updatedChats,
                showNewChatSheet = false,
                errorBanner = null
            )
        }
        refreshMessages(chatId, showSpinner = true, markRead = true)
    }

    fun openGroupInfo(chatId: String) {
        NotificationHelper.activeChatId = null
        _uiState.update {
            it.copy(currentScreen = AppScreen.GroupInfo(chatId), errorBanner = null)
        }
        loadGroupMembers(chatId)
        loadDirectoryProfiles()
    }

    fun openProfile() {
        val userId = _uiState.value.session?.user?.id
        NotificationHelper.activeChatId = null
        _uiState.update {
            it.copy(
                currentScreen = AppScreen.Profile,
                errorBanner = null,
                infoBanner = null,
                passwordSuccessMessage = null,
                passwordErrorMessage = null
            )
        }
        if (userId != null) {
            refreshCurrentUserAvatar(userId)
        }
    }

    fun uploadProfileAvatar(uri: Uri, cleanupFile: File? = null) {
        val userId = _uiState.value.session?.user?.id ?: run {
            cleanupFile?.delete()
            return
        }
        if (_uiState.value.isUploadingAvatar) {
            cleanupFile?.delete()
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isUploadingAvatar = true, errorBanner = null, infoBanner = null) }
            try {
                val jpegBytes = compressAvatarImage(getApplication(), uri).getOrThrow()
                val signedUrl = supabase.uploadAvatar(userId, jpegBytes).getOrThrow()
                _uiState.update { state ->
                    val updatedSession = state.session?.let { s ->
                        if (s.user.id == userId) {
                            s.copy(user = s.user.copy(avatarUrl = signedUrl))
                        } else s
                    }
                    state.copy(
                        session = updatedSession,
                        isUploadingAvatar = false,
                        infoBanner = "Profile photo updated."
                    )
                }
                refreshChats(showSpinner = false)
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isUploadingAvatar = false,
                        errorBanner = err.message ?: "Unable to upload profile photo."
                    )
                }
            } finally {
                cleanupFile?.delete()
            }
        }
    }

    fun updatePassword(
        newPassword: String,
        confirmPassword: String,
        onUpdated: () -> Unit = {}
    ) {
        when {
            newPassword.length < 6 -> {
                _uiState.update {
                    it.copy(
                        passwordErrorMessage = "Password must be at least 6 characters.",
                        passwordSuccessMessage = null
                    )
                }
                return
            }
            newPassword != confirmPassword -> {
                _uiState.update {
                    it.copy(
                        passwordErrorMessage = "Passwords do not match.",
                        passwordSuccessMessage = null
                    )
                }
                return
            }
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isUpdatingPassword = true,
                    passwordErrorMessage = null,
                    passwordSuccessMessage = null
                )
            }
            supabase.updatePassword(newPassword)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            isUpdatingPassword = false,
                            passwordSuccessMessage = "Password updated successfully.",
                            passwordErrorMessage = null
                        )
                    }
                    onUpdated()
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isUpdatingPassword = false,
                            passwordErrorMessage = err.message ?: "Unable to update password.",
                            passwordSuccessMessage = null
                        )
                    }
                }
        }
    }

    fun clearPasswordMessages() {
        _uiState.update { it.copy(passwordSuccessMessage = null, passwordErrorMessage = null) }
    }

    fun navigateBack() {
        when (val current = _uiState.value.currentScreen) {
            is AppScreen.GroupInfo -> {
                NotificationHelper.activeChatId = current.chatId
                _uiState.update { it.copy(currentScreen = AppScreen.Conversation(current.chatId)) }
            }
            is AppScreen.Conversation -> {
                NotificationHelper.activeChatId = null
                voicePlayer.release()
                _uiState.update { it.copy(currentScreen = AppScreen.ChatList) }
                refreshChats(showSpinner = false)
            }
            is AppScreen.Profile -> {
                _uiState.update {
                    it.copy(
                        currentScreen = AppScreen.ChatList,
                        passwordSuccessMessage = null,
                        passwordErrorMessage = null
                    )
                }
                refreshChats(showSpinner = false)
            }
            is AppScreen.ChatList -> Unit
        }
    }

    fun clearBanners() {
        _uiState.update { it.copy(errorBanner = null, infoBanner = null) }
    }

    // -------------------------------------------------------------------------
    // Chats & Directory
    // -------------------------------------------------------------------------

    fun refreshChats(showSpinner: Boolean = true) {
        val userId = _uiState.value.session?.user?.id ?: return
        viewModelScope.launch {
            if (showSpinner) _uiState.update { it.copy(isLoadingChats = true) }
            runCatching {
                supabase.fetchChatSummaries(userId)
            }.onSuccess { list ->
                val activeOpenId = (_uiState.value.currentScreen as? AppScreen.Conversation)?.chatId
                val adjusted = list.map { chat ->
                    if (chat.id == activeOpenId) chat.copy(unreadCount = 0) else chat
                }
                _uiState.update { it.copy(chats = adjusted, isLoadingChats = false) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingChats = false,
                        errorBanner = if (showSpinner) err.message else it.errorBanner
                    )
                }
            }
        }
    }

    fun loadDirectoryProfiles(query: String = "") {
        val currentUserId = _uiState.value.session?.user?.id
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingProfiles = true) }
            runCatching {
                supabase.fetchProfiles(query = query, excludeUserId = currentUserId)
            }.onSuccess { profiles ->
                _uiState.update { it.copy(directoryProfiles = profiles, isLoadingProfiles = false) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingProfiles = false,
                        errorBanner = err.message ?: "Unable to load users."
                    )
                }
            }
        }
    }

    fun startDirectMessage(otherUser: Profile) {
        val currentUserId = _uiState.value.session?.user?.id ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isCreatingChat = true, errorBanner = null) }
            runCatching {
                supabase.createChatWithMembers(
                    isGroup = false,
                    name = null,
                    memberIds = listOf(currentUserId, otherUser.id)
                )
            }.onSuccess { chatId ->
                runCatching { supabase.fetchChatSummaries(currentUserId) }.onSuccess { updated ->
                    _uiState.update { it.copy(chats = updated) }
                }
                _uiState.update { it.copy(isCreatingChat = false, showNewChatSheet = false) }
                openChat(chatId)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isCreatingChat = false,
                        errorBanner = err.message ?: "Could not start direct message."
                    )
                }
            }
        }
    }

    fun createGroupChat(groupName: String, selectedMembers: List<Profile>) {
        val currentUserId = _uiState.value.session?.user?.id ?: return
        val cleanName = groupName.trim()
        if (cleanName.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Please enter a group name.") }
            return
        }
        if (selectedMembers.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Select at least one friend for the group.") }
            return
        }
        val memberIds = (selectedMembers.map { it.id } + currentUserId).distinct()
        viewModelScope.launch {
            _uiState.update { it.copy(isCreatingChat = true, errorBanner = null) }
            runCatching {
                supabase.createChatWithMembers(
                    isGroup = true,
                    name = cleanName,
                    memberIds = memberIds
                )
            }.onSuccess { chatId ->
                runCatching { supabase.fetchChatSummaries(currentUserId) }.onSuccess { updated ->
                    _uiState.update { it.copy(chats = updated) }
                }
                _uiState.update { it.copy(isCreatingChat = false, showNewChatSheet = false) }
                openChat(chatId)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isCreatingChat = false,
                        errorBanner = err.message ?: "Could not create group chat."
                    )
                }
            }
        }
    }

    fun loadGroupMembers(chatId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMembers = true) }
            runCatching {
                supabase.fetchChatMembers(chatId)
            }.onSuccess { members ->
                _uiState.update { it.copy(groupMembers = members, isLoadingMembers = false) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingMembers = false,
                        errorBanner = err.message ?: "Unable to load members."
                    )
                }
            }
        }
    }

    fun addMembersToGroup(chatId: String, profiles: List<Profile>) {
        if (profiles.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isAddingMember = true, errorBanner = null) }
            runCatching {
                supabase.addMembersToChat(chatId, profiles.map { it.id })
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isAddingMember = false,
                        infoBanner = if (profiles.size == 1) {
                            "Added ${profiles.first().displayName} to the group."
                        } else {
                            "Added ${profiles.size} members to the group."
                        }
                    )
                }
                loadGroupMembers(chatId)
                refreshChats(showSpinner = false)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isAddingMember = false,
                        errorBanner = err.message ?: "Unable to add member."
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Messages & Media
    // -------------------------------------------------------------------------

    fun refreshMessages(chatId: String, showSpinner: Boolean = false, markRead: Boolean = false) {
        val currentUserId = _uiState.value.session?.user?.id
        viewModelScope.launch {
            if (showSpinner && _uiState.value.messagesByChat[chatId].isNullOrEmpty()) {
                _uiState.update { it.copy(isLoadingMessages = true) }
            }
            runCatching {
                supabase.fetchMessages(chatId)
            }.onSuccess { list ->
                _uiState.update { state ->
                    val map = state.messagesByChat.toMutableMap()
                    val pending = map[chatId].orEmpty().filter { it.isPending }
                    map[chatId] = (list + pending).sortedBy { it.createdAtMillis }
                    state.copy(messagesByChat = map, isLoadingMessages = false)
                }
                if (markRead && currentUserId != null) {
                    supabase.markChatRead(chatId, currentUserId)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingMessages = false,
                        errorBanner = if (showSpinner) err.message else it.errorBanner
                    )
                }
            }
        }
    }

    fun sendText(chatId: String, text: String) {
        val clean = text.trim()
        val userId = _uiState.value.session?.user?.id ?: return
        if (clean.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSendingMessage = true, errorBanner = null) }
            runCatching {
                supabase.sendTextMessage(chatId, userId, clean)
            }.onSuccess { created ->
                appendLocalMessage(chatId, created)
                _uiState.update { it.copy(isSendingMessage = false) }
                refreshChats(showSpinner = false)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSendingMessage = false,
                        errorBanner = err.message ?: "Failed to send message."
                    )
                }
            }
        }
    }

    fun sendLocationPin(chatId: String, pin: LocationPin) {
        val userId = _uiState.value.session?.user?.id ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSendingMessage = true, errorBanner = null) }
            runCatching {
                supabase.sendLocationMessage(chatId, userId, pin)
            }.onSuccess { created ->
                appendLocalMessage(chatId, created.copy(locationPin = created.locationPin ?: pin))
                _uiState.update { it.copy(isSendingMessage = false) }
                refreshChats(showSpinner = false)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSendingMessage = false,
                        errorBanner = err.message ?: "Failed to share location."
                    )
                }
            }
        }
    }

    fun sendPickedMedia(
        chatId: String,
        uri: Uri,
        forceVideo: Boolean? = null,
        cleanupFile: File? = null
    ) {
        val userId = _uiState.value.session?.user?.id ?: run {
            cleanupFile?.delete()
            return
        }
        val isVideo = forceVideo ?: isVideoUri(getApplication(), uri)
        val pendingId = "pending-${UUID.randomUUID()}"
        val nowMs = System.currentTimeMillis()
        val optimisticMessage = ChatMessage(
            id = pendingId,
            chatId = chatId,
            senderId = userId,
            content = if (isVideo) "Video" else "Photo",
            messageType = if (isVideo) MessageType.VIDEO else MessageType.IMAGE,
            createdAt = nowIsoUtc(),
            createdAtMillis = nowMs,
            localPreviewUri = uri.toString(),
            uploadProgress = 0f,
            isCompressing = !isVideo
        )
        cleanupFile?.let { activeTempFiles[pendingId] = it }
        appendLocalMessage(chatId, optimisticMessage)
        updateUploadingFlag()

        val job = viewModelScope.launch {
            _uiState.update { it.copy(errorBanner = null) }
            try {
                val picked = readMediaFromUri(
                    context = getApplication(),
                    uri = uri,
                    forceVideo = forceVideo
                ).getOrThrow()

                updatePendingProgress(chatId, pendingId, progress = 0.02f, isCompressing = false)

                val created = supabase.uploadAndSendMediaMessage(
                    chatId = chatId,
                    senderId = userId,
                    filename = picked.filename,
                    bytes = picked.bytes,
                    mimeType = picked.mimeType,
                    messageType = picked.messageType,
                    onProgress = { progress ->
                        updatePendingProgress(chatId, pendingId, progress = progress, isCompressing = false)
                    }
                )
                replacePendingMessage(chatId, pendingId, created)
                refreshChats(showSpinner = false)
            } catch (_: CancellationException) {
                removePendingMessage(chatId, pendingId)
            } catch (err: Throwable) {
                removePendingMessage(chatId, pendingId)
                _uiState.update {
                    it.copy(errorBanner = err.message ?: "Media upload failed.")
                }
            } finally {
                activeUploadJobs.remove(pendingId)
                activeTempFiles.remove(pendingId)?.delete()
                updateUploadingFlag()
            }
        }
        activeUploadJobs[pendingId] = job
    }

    fun sendVoiceNote(chatId: String, file: File, durationMs: Long) {
        val userId = _uiState.value.session?.user?.id ?: run {
            file.delete()
            return
        }
        val pendingId = "pending-${UUID.randomUUID()}"
        val optimisticMessage = ChatMessage(
            id = pendingId,
            chatId = chatId,
            senderId = userId,
            content = "Voice note",
            messageType = MessageType.AUDIO,
            durationMs = durationMs,
            createdAt = nowIsoUtc(),
            createdAtMillis = System.currentTimeMillis(),
            uploadProgress = 0.02f,
            isCompressing = false
        )
        activeTempFiles[pendingId] = file
        appendLocalMessage(chatId, optimisticMessage)
        updateUploadingFlag()

        val job = viewModelScope.launch {
            _uiState.update { it.copy(errorBanner = null) }
            try {
                val bytes = file.readBytes()
                val filename = "voice_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.m4a"
                val created = supabase.uploadAndSendMediaMessage(
                    chatId = chatId,
                    senderId = userId,
                    filename = filename,
                    bytes = bytes,
                    mimeType = "audio/mp4",
                    messageType = MessageType.AUDIO,
                    durationMs = durationMs,
                    onProgress = { progress ->
                        updatePendingProgress(chatId, pendingId, progress = progress, isCompressing = false)
                    }
                )
                replacePendingMessage(chatId, pendingId, created)
                refreshChats(showSpinner = false)
            } catch (_: CancellationException) {
                removePendingMessage(chatId, pendingId)
            } catch (err: Throwable) {
                removePendingMessage(chatId, pendingId)
                _uiState.update {
                    it.copy(errorBanner = err.message ?: "Voice note upload failed.")
                }
            } finally {
                activeUploadJobs.remove(pendingId)
                activeTempFiles.remove(pendingId)?.delete()
                updateUploadingFlag()
            }
        }
        activeUploadJobs[pendingId] = job
    }

    fun cancelUpload(chatId: String, pendingMessageId: String) {
        activeUploadJobs.remove(pendingMessageId)?.cancel()
        activeTempFiles.remove(pendingMessageId)?.delete()
        removePendingMessage(chatId, pendingMessageId)
        updateUploadingFlag()
    }

    fun toggleVoicePlayback(message: ChatMessage) {
        if (message.isPending) return
        val url = message.signedMediaUrl
        if (!url.isNullOrBlank()) {
            voicePlayer.toggle(message.id, url)
            return
        }
        val path = message.mediaPath ?: return
        viewModelScope.launch {
            runCatching { supabase.getSignedUrl(path) }
                .onSuccess { signed -> voicePlayer.toggle(message.id, signed) }
                .onFailure { err ->
                    _uiState.update { it.copy(errorBanner = err.message ?: "Unable to play voice note.") }
                }
        }
    }

    fun seekVoicePlayback(messageId: String, fraction: Float) {
        voicePlayer.seekTo(messageId, fraction)
    }

    private fun updateUploadingFlag() {
        _uiState.update { it.copy(isUploadingMedia = activeUploadJobs.isNotEmpty()) }
    }

    private fun updatePendingProgress(
        chatId: String,
        pendingId: String,
        progress: Float,
        isCompressing: Boolean
    ) {
        _uiState.update { state ->
            val list = state.messagesByChat[chatId] ?: return@update state
            val updated = list.map { msg ->
                if (msg.id == pendingId) {
                    msg.copy(uploadProgress = progress.coerceIn(0f, 1f), isCompressing = isCompressing)
                } else msg
            }
            val map = state.messagesByChat.toMutableMap().apply { put(chatId, updated) }
            state.copy(messagesByChat = map)
        }
    }

    private fun replacePendingMessage(chatId: String, pendingId: String, realMessage: ChatMessage) {
        _uiState.update { state ->
            val current = state.messagesByChat[chatId].orEmpty()
            val merged = (current.filterNot { it.id == pendingId || it.id == realMessage.id } + realMessage)
                .sortedBy { it.createdAtMillis }
            val map = state.messagesByChat.toMutableMap().apply { put(chatId, merged) }
            state.copy(messagesByChat = map)
        }
    }

    private fun removePendingMessage(chatId: String, pendingId: String) {
        _uiState.update { state ->
            val current = state.messagesByChat[chatId] ?: return@update state
            val updated = current.filterNot { it.id == pendingId }
            val map = state.messagesByChat.toMutableMap().apply { put(chatId, updated) }
            state.copy(messagesByChat = map)
        }
    }

    private fun appendLocalMessage(chatId: String, message: ChatMessage) {
        _uiState.update { state ->
            val current = state.messagesByChat[chatId].orEmpty()
            val merged = (current.filterNot { it.id == message.id } + message)
                .sortedBy { it.createdAtMillis }
            val updatedMap = state.messagesByChat.toMutableMap().apply { put(chatId, merged) }
            state.copy(messagesByChat = updatedMap)
        }
    }

    override fun onCleared() {
        super.onCleared()
        NotificationHelper.activeChatId = null
        activeUploadJobs.values.forEach { it.cancel() }
        activeUploadJobs.clear()
        activeTempFiles.values.forEach { it.delete() }
        activeTempFiles.clear()
        voicePlayer.release()
        stopRealtimeSync()
    }
}
