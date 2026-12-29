package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppScreen
import com.example.data.AudioPlaybackState
import com.example.data.AuthSession
import com.example.data.ChatFilter
import com.example.data.ChatMember
import com.example.data.ChatMessage
import com.example.data.ChatSummary
import com.example.data.LocationPin
import com.example.data.MessageType
import com.example.data.Profile
import com.example.data.SecureSessionStore
import com.example.data.SupabaseClient
import com.example.data.VoiceNotePlayer
import com.example.data.readMediaFromUri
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
    val audioPlayback: AudioPlaybackState = AudioPlaybackState()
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
                startRealtimeSync()
            }
        }
    }

    private fun startRealtimeSync() {
        realtimeJob?.cancel()
        pollingJob?.cancel()

        realtimeJob = viewModelScope.launch {
            runCatching {
                supabase.observeRealtimeChanges().collect {
                    onRemoteChangeDetected()
                }
            }
        }

        // Foreground fallback poll every 6s in case Realtime isn't enabled on user's tables
        pollingJob = viewModelScope.launch {
            while (isActive) {
                delay(6_000L)
                if (_uiState.value.session != null) {
                    refreshChats(showSpinner = false)
                    val openChatId = (_uiState.value.currentScreen as? AppScreen.Conversation)?.chatId
                    if (openChatId != null) {
                        refreshMessages(openChatId, showSpinner = false, markRead = true)
                    }
                }
            }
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

    fun signIn(username: String, password: String) {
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
                refreshChats(showSpinner = true)
                startRealtimeSync()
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

    fun signUp(displayName: String, username: String, password: String) {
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
                    refreshChats(showSpinner = true)
                    startRealtimeSync()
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
        voicePlayer.release()
        stopRealtimeSync()
        viewModelScope.launch {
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
        _uiState.update {
            it.copy(currentScreen = AppScreen.GroupInfo(chatId), errorBanner = null)
        }
        loadGroupMembers(chatId)
        loadDirectoryProfiles()
    }

    fun navigateBack() {
        when (val current = _uiState.value.currentScreen) {
            is AppScreen.GroupInfo -> {
                _uiState.update { it.copy(currentScreen = AppScreen.Conversation(current.chatId)) }
            }
            is AppScreen.Conversation -> {
                voicePlayer.release()
                _uiState.update { it.copy(currentScreen = AppScreen.ChatList) }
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
                    map[chatId] = list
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

    fun sendPickedMedia(chatId: String, uri: Uri) {
        val userId = _uiState.value.session?.user?.id ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isUploadingMedia = true, errorBanner = null) }
            val pickedResult = readMediaFromUri(getApplication(), uri)
            val picked = pickedResult.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        isUploadingMedia = false,
                        errorBanner = err.message ?: "Could not read selected file."
                    )
                }
                return@launch
            }

            runCatching {
                supabase.uploadAndSendMediaMessage(
                    chatId = chatId,
                    senderId = userId,
                    filename = picked.filename,
                    bytes = picked.bytes,
                    mimeType = picked.mimeType,
                    messageType = picked.messageType
                )
            }.onSuccess { created ->
                appendLocalMessage(chatId, created)
                _uiState.update { it.copy(isUploadingMedia = false) }
                refreshChats(showSpinner = false)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isUploadingMedia = false,
                        errorBanner = err.message ?: "Media upload failed."
                    )
                }
            }
        }
    }

    fun sendVoiceNote(chatId: String, file: File, durationMs: Long) {
        val userId = _uiState.value.session?.user?.id ?: run {
            file.delete()
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isUploadingMedia = true, errorBanner = null) }
            runCatching {
                val bytes = file.readBytes()
                val filename = "voice_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.m4a"
                supabase.uploadAndSendMediaMessage(
                    chatId = chatId,
                    senderId = userId,
                    filename = filename,
                    bytes = bytes,
                    mimeType = "audio/mp4",
                    messageType = MessageType.AUDIO,
                    durationMs = durationMs
                )
            }.onSuccess { created ->
                file.delete()
                appendLocalMessage(chatId, created)
                _uiState.update { it.copy(isUploadingMedia = false) }
                refreshChats(showSpinner = false)
            }.onFailure { err ->
                file.delete()
                _uiState.update {
                    it.copy(
                        isUploadingMedia = false,
                        errorBanner = err.message ?: "Voice note upload failed."
                    )
                }
            }
        }
    }

    fun toggleVoicePlayback(message: ChatMessage) {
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
        voicePlayer.release()
        stopRealtimeSync()
    }
}
