package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.AppScreen
import com.example.notifications.NotificationHelper
import com.example.ui.ChatViewModel
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ChatConversationScreen
import com.example.ui.screens.ChatListScreen
import com.example.ui.screens.GroupInfoScreen
import com.example.ui.screens.IncomingCallScreen
import com.example.ui.screens.NewChatSheet
import com.example.ui.screens.ProfileScreen
import com.example.ui.theme.RelayTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val pendingNotificationChatId = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        NotificationHelper.ensureMessageChannel(this)
        pendingNotificationChatId.value = NotificationHelper.extractChatIdFromIntent(intent)

        setContent {
            RelayTheme {
                val viewModel: ChatViewModel = viewModel()
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val notificationChatId by pendingNotificationChatId.collectAsStateWithLifecycle()
                val session = state.session

                var requestedNotificationPermission by rememberSaveable { mutableStateOf(false) }
                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) {
                        viewModel.syncFcmToken()
                    }
                }

                LaunchedEffect(session?.user?.id) {
                    if (session != null &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !requestedNotificationPermission &&
                        !NotificationHelper.hasNotificationPermission(this@MainActivity)
                    ) {
                        requestedNotificationPermission = true
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }

                LaunchedEffect(notificationChatId, session?.user?.id) {
                    val targetChatId = notificationChatId ?: return@LaunchedEffect
                    pendingNotificationChatId.value = null
                    viewModel.handleNotificationChatIntent(targetChatId)
                }

                if (session == null) {
                    AuthScreen(
                        isSupabaseConfigured = state.isSupabaseConfigured,
                        isBusy = state.isAuthBusy,
                        errorMessage = state.authError,
                        infoMessage = state.authInfo,
                        onSignIn = viewModel::signIn,
                        onSignUp = viewModel::signUp,
                        onClearMessages = viewModel::clearAuthMessages
                    )
                } else {
                    when (val screen = state.currentScreen) {
                        AppScreen.ChatList -> {
                            ChatListScreen(
                                currentUser = session.user,
                                chats = state.filteredChats,
                                isLoading = state.isLoadingChats,
                                searchQuery = state.chatSearchQuery,
                                selectedFilter = state.selectedFilter,
                                errorBanner = state.errorBanner,
                                onSearchChanged = viewModel::updateChatSearch,
                                onFilterSelected = viewModel::selectFilter,
                                onRefresh = { viewModel.refreshChats(showSpinner = true) },
                                onChatClick = viewModel::openChat,
                                onNewChatClick = viewModel::openNewChatSheet,
                                onOpenProfile = viewModel::openProfile,
                                onDismissError = viewModel::clearBanners
                            )
                        }

                        is AppScreen.Conversation -> {
                            val chat = state.chats.firstOrNull { it.id == screen.chatId }
                            if (chat != null) {
                                ChatConversationScreen(
                                    chat = chat,
                                    currentUserId = session.user.id,
                                    messages = state.messagesByChat[screen.chatId].orEmpty(),
                                    isLoadingMessages = state.isLoadingMessages,
                                    isSending = state.isSendingMessage,
                                    isUploadingMedia = state.isUploadingMedia,
                                    audioPlayback = state.audioPlayback,
                                    errorBanner = state.errorBanner,
                                    onBack = viewModel::navigateBack,
                                    onOpenInfo = { viewModel.openGroupInfo(screen.chatId) },
                                    onSendText = { viewModel.sendText(screen.chatId, it) },
                                    onSendMediaUri = { uri, forceVideo, cleanupFile ->
                                        viewModel.sendPickedMedia(screen.chatId, uri, forceVideo, cleanupFile)
                                    },
                                    onCancelUpload = { msgId -> viewModel.cancelUpload(screen.chatId, msgId) },
                                    onSendVoiceNote = { file, dur -> viewModel.sendVoiceNote(screen.chatId, file, dur) },
                                    onSendLocationPin = { viewModel.sendLocationPin(screen.chatId, it) },
                                    onToggleVoicePlay = viewModel::toggleVoicePlayback,
                                    onSeekVoice = viewModel::seekVoicePlayback,
                                    onStartCall = { callType ->
                                        viewModel.startCall(chat, callType) { callIntent ->
                                            try {
                                                startActivity(callIntent)
                                            } catch (t: Throwable) {
                                                viewModel.reportCallError(t)
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    "${t::class.java.simpleName}: ${t.message}",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    },
                                    onDismissError = viewModel::clearBanners
                                )
                            } else {
                                ChatListScreen(
                                    currentUser = session.user,
                                    chats = state.filteredChats,
                                    isLoading = true,
                                    searchQuery = state.chatSearchQuery,
                                    selectedFilter = state.selectedFilter,
                                    errorBanner = state.errorBanner,
                                    onSearchChanged = viewModel::updateChatSearch,
                                    onFilterSelected = viewModel::selectFilter,
                                    onRefresh = { viewModel.refreshChats(showSpinner = true) },
                                    onChatClick = viewModel::openChat,
                                    onNewChatClick = viewModel::openNewChatSheet,
                                    onOpenProfile = viewModel::openProfile,
                                    onDismissError = viewModel::clearBanners
                                )
                            }
                        }

                        is AppScreen.GroupInfo -> {
                            val chat = state.chats.firstOrNull { it.id == screen.chatId }
                            if (chat != null) {
                                GroupInfoScreen(
                                    chat = chat,
                                    members = state.groupMembers,
                                    directoryProfiles = state.directoryProfiles,
                                    isLoadingMembers = state.isLoadingMembers,
                                    isAddingMember = state.isAddingMember,
                                    infoBanner = state.infoBanner,
                                    errorBanner = state.errorBanner,
                                    onBack = viewModel::navigateBack,
                                    onAddMembers = { profiles -> viewModel.addMembersToGroup(screen.chatId, profiles) },
                                    onDismissBanners = viewModel::clearBanners
                                )
                            } else {
                                androidx.compose.runtime.LaunchedEffect(screen.chatId) {
                                    viewModel.navigateBack()
                                }
                            }
                        }

                        AppScreen.Profile -> {
                            ProfileScreen(
                                currentUser = session.user,
                                isUploadingAvatar = state.isUploadingAvatar,
                                isUpdatingPassword = state.isUpdatingPassword,
                                infoBanner = state.infoBanner,
                                errorBanner = state.errorBanner,
                                passwordSuccessMessage = state.passwordSuccessMessage,
                                passwordErrorMessage = state.passwordErrorMessage,
                                onBack = viewModel::navigateBack,
                                onUploadAvatar = viewModel::uploadProfileAvatar,
                                onUpdatePassword = viewModel::updatePassword,
                                onSignOut = viewModel::signOut,
                                onDismissBanners = viewModel::clearBanners,
                                onClearPasswordMessages = viewModel::clearPasswordMessages
                            )
                        }
                    }

                    if (state.showNewChatSheet) {
                        NewChatSheet(
                            profiles = state.directoryProfiles,
                            isLoadingProfiles = state.isLoadingProfiles,
                            isCreating = state.isCreatingChat,
                            onDismiss = viewModel::dismissNewChatSheet,
                            onStartDirect = viewModel::startDirectMessage,
                            onCreateGroup = viewModel::createGroupChat
                        )
                    }

                    state.incomingCall?.let { ringingCall ->
                        IncomingCallScreen(
                            call = ringingCall,
                            onAccept = {
                                viewModel.acceptIncomingCall(ringingCall) { callIntent ->
                                    try {
                                        startActivity(callIntent)
                                        true
                                    } catch (t: Throwable) {
                                        viewModel.reportCallError(t)
                                        Toast.makeText(
                                            this@MainActivity,
                                            "${t::class.java.simpleName}: ${t.message}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        false
                                    }
                                }
                            },
                            onDecline = { viewModel.declineIncomingCall(ringingCall) }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val chatId = NotificationHelper.extractChatIdFromIntent(intent)
        if (!chatId.isNullOrBlank()) {
            pendingNotificationChatId.value = chatId
        }
    }
}
