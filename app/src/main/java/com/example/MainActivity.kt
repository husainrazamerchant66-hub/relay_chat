package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.AppScreen
import com.example.ui.ChatViewModel
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ChatConversationScreen
import com.example.ui.screens.ChatListScreen
import com.example.ui.screens.GroupInfoScreen
import com.example.ui.screens.NewChatSheet
import com.example.ui.theme.RelayTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RelayTheme {
                val viewModel: ChatViewModel = viewModel()
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val session = state.session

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
                                onSignOut = viewModel::signOut,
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
                                    onSendMediaUri = { viewModel.sendPickedMedia(screen.chatId, it) },
                                    onSendVoiceNote = { file, dur -> viewModel.sendVoiceNote(screen.chatId, file, dur) },
                                    onSendLocationPin = { viewModel.sendLocationPin(screen.chatId, it) },
                                    onToggleVoicePlay = viewModel::toggleVoicePlayback,
                                    onSeekVoice = viewModel::seekVoicePlayback,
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
                                    onSignOut = viewModel::signOut,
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
                }
            }
        }
    }
}
