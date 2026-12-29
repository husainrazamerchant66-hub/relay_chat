package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.R
import com.example.data.AudioPlaybackState
import com.example.data.ChatMessage
import com.example.data.ChatSummary
import com.example.data.LocationPin
import com.example.data.MessageType
import com.example.data.VoiceNoteRecorder
import com.example.data.fetchCurrentDeviceLocation
import com.example.data.formatDateSeparator
import com.example.data.formatDuration
import com.example.data.formatMessageTime
import com.example.data.isSameDay
import com.example.ui.components.ChatWallpaperPattern
import com.example.ui.components.FullScreenImageDialog
import com.example.ui.components.FullScreenMapDialog
import com.example.ui.components.FullScreenVideoDialog
import com.example.ui.components.LocationPickerDialog
import com.example.ui.components.OsmMapPreview
import com.example.ui.components.UserAvatar
import com.example.ui.components.VoiceNoteBubbleContent
import com.example.ui.theme.LocalRelayColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatConversationScreen(
    chat: ChatSummary,
    currentUserId: String,
    messages: List<ChatMessage>,
    isLoadingMessages: Boolean,
    isSending: Boolean,
    isUploadingMedia: Boolean,
    audioPlayback: AudioPlaybackState,
    errorBanner: String?,
    onBack: () -> Unit,
    onOpenInfo: () -> Unit,
    onSendText: (String) -> Unit,
    onSendMediaUri: (android.net.Uri) -> Unit,
    onSendVoiceNote: (File, Long) -> Unit,
    onSendLocationPin: (LocationPin) -> Unit,
    onToggleVoicePlay: (ChatMessage) -> Unit,
    onSeekVoice: (String, Float) -> Unit,
    onDismissError: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val relayColors = LocalRelayColors.current
    val listState = rememberLazyListState()
    val density = LocalDensity.current

    var draft by remember { mutableStateOf("") }
    var showAttachSheet by remember { mutableStateOf(false) }
    var localHintBanner by remember { mutableStateOf<String?>(null) }

    // Media & Map viewers
    var viewingImage by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var viewingVideoUrl by remember { mutableStateOf<String?>(null) }
    var viewingMapPin by remember { mutableStateOf<LocationPin?>(null) }

    // Location picker state
    var showLocationPicker by remember { mutableStateOf(false) }
    var pickerLat by remember { mutableDoubleStateOf(37.7749) }
    var pickerLng by remember { mutableDoubleStateOf(-122.4194) }
    var isLocating by remember { mutableStateOf(false) }

    // Voice note recorder
    val recorder = remember { VoiceNoteRecorder(context.applicationContext) }
    var isRecording by remember { mutableStateOf(false) }
    var isCancellingRecording by remember { mutableStateOf(false) }
    var recordElapsedMs by remember { mutableLongStateOf(0L) }

    DisposableEffect(Unit) {
        onDispose { recorder.stopAndDiscard() }
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            recordElapsedMs = 0L
            while (isRecording) {
                delay(150L)
                recordElapsedMs += 150L
            }
        }
    }

    // Auto-scroll to newest message
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    // Zero-permission Android Photo Picker launchers
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onSendMediaUri(uri)
    }
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onSendMediaUri(uri)
    }

    // Audio recording runtime permission
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            localHintBanner = "Microphone permission is needed to record voice notes."
        } else {
            localHintBanner = "Hold the mic button to record a voice note."
        }
    }

    fun fetchAndApplyLocation() {
        scope.launch {
            isLocating = true
            val loc = fetchCurrentDeviceLocation(context)
            if (loc != null) {
                pickerLat = loc.latitude
                pickerLng = loc.longitude
            } else {
                localHintBanner = "Could not get GPS fix yet — drag the map pin to adjust."
            }
            isLocating = false
        }
    }

    // Location runtime permission (coarse preferred, fine optional)
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        showLocationPicker = true
        if (granted) {
            fetchAndApplyLocation()
        } else {
            localHintBanner = "Location permission denied — drag the map to place your pin manually."
        }
    }

    fun launchLocationPicker() {
        val hasCoarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasFine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCoarse || hasFine) {
            showLocationPicker = true
            fetchAndApplyLocation()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.ACCESS_FINE_LOCATION
                )
            )
        }
    }

    Scaffold(
        containerColor = relayColors.chatBackdrop,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("chat_back_button")) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenInfo)
                            .testTag("chat_header_info_button")
                    ) {
                        UserAvatar(
                            initials = chat.initials,
                            seedKey = chat.id,
                            imageUrl = chat.avatarUrl ?: chat.otherMember?.avatarUrl,
                            isGroup = chat.isGroup,
                            size = 40.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = chat.displayTitle(),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (chat.isGroup) {
                                    val count = chat.members.size
                                    if (count > 0) "$count members · Tap for info" else "Group info"
                                } else {
                                    chat.otherMember?.safeHandle ?: "Direct message"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenInfo,
                        modifier = Modifier.testTag("group_info_icon_button")
                    ) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = stringResource(R.string.cd_group_info)
                        )
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Column {
                    AnimatedVisibility(visible = isUploadingMedia) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = stringResource(R.string.uploading_media),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        if (isRecording) {
                            RecordingBar(
                                elapsedMs = recordElapsedMs,
                                isCancelling = isCancellingRecording,
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            IconButton(
                                onClick = { showAttachSheet = true },
                                modifier = Modifier.testTag("attach_button")
                            ) {
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = stringResource(R.string.cd_attach),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }

                            OutlinedTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                placeholder = { Text(stringResource(R.string.message_hint)) },
                                maxLines = 5,
                                shape = RoundedCornerShape(24.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                                    unfocusedBorderColor = Color.Transparent
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("message_input")
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        if (draft.isNotBlank() && !isRecording) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .clickable(enabled = !isSending) {
                                        val text = draft
                                        draft = ""
                                        onSendText(text)
                                    }
                                    .testTag("send_message_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = stringResource(R.string.cd_send),
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        } else {
                            val cancelThresholdPx = with(density) { (-90).dp.toPx() }
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isRecording && isCancellingRecording) relayColors.recordingAccent
                                        else MaterialTheme.colorScheme.primary
                                    )
                                    .pointerInput(Unit) {
                                        awaitEachGesture {
                                            awaitFirstDown(requireUnconsumed = false)
                                            val granted = ContextCompat.checkSelfPermission(
                                                context, Manifest.permission.RECORD_AUDIO
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (!granted) {
                                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                return@awaitEachGesture
                                            }
                                            val started = recorder.start().isSuccess
                                            if (!started) {
                                                localHintBanner = "Unable to start microphone recorder."
                                                return@awaitEachGesture
                                            }
                                            isRecording = true
                                            isCancellingRecording = false
                                            var totalDragX = 0f

                                            try {
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val change = event.changes.firstOrNull() ?: break
                                                    if (!change.pressed) break
                                                    totalDragX += change.positionChange().x
                                                    isCancellingRecording = totalDragX < cancelThresholdPx
                                                    change.consume()
                                                }
                                            } finally {
                                                val cancelled = isCancellingRecording
                                                isRecording = false
                                                isCancellingRecording = false
                                                if (cancelled) {
                                                    recorder.stopAndDiscard()
                                                    localHintBanner = "Voice note cancelled."
                                                } else {
                                                    val recorded = recorder.stopAndRead()
                                                    if (recorded != null) {
                                                        onSendVoiceNote(recorded.first, recorded.second)
                                                    } else {
                                                        localHintBanner = "Hold longer to record a voice note."
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    .testTag("hold_to_record_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isRecording && isCancellingRecording) Icons.Filled.DeleteOutline else Icons.Filled.Mic,
                                    contentDescription = stringResource(R.string.cd_record_voice),
                                    tint = if (isRecording && isCancellingRecording) Color.White else MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            ChatWallpaperPattern(
                dotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
            )

            Column(modifier = Modifier.fillMaxSize()) {
                val bannerText = errorBanner ?: localHintBanner
                AnimatedVisibility(visible = !bannerText.isNullOrBlank()) {
                    Surface(
                        color = if (errorBanner != null) MaterialTheme.colorScheme.errorContainer
                        else MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth().clickable {
                            onDismissError()
                            localHintBanner = null
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = bannerText.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (errorBanner != null) MaterialTheme.colorScheme.onErrorContainer
                                else MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    onDismissError()
                                    localHintBanner = null
                                }
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.cd_close),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                when {
                    isLoadingMessages && messages.isEmpty() -> {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }

                    messages.isEmpty() -> {
                        Column(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                                shape = RoundedCornerShape(20.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = stringResource(R.string.empty_messages_title),
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.empty_messages_body),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            itemsIndexed(messages, key = { _, msg -> msg.id }) { index, message ->
                                val showDateHeader = index == 0 || !isSameDay(
                                    messages[index - 1].createdAtMillis,
                                    message.createdAtMillis
                                )
                                if (showDateHeader) {
                                    DateSeparatorPill(formatDateSeparator(message.createdAtMillis))
                                }

                                val isMine = message.senderId == currentUserId
                                val showSenderName = chat.isGroup && !isMine && (
                                    index == 0 ||
                                        messages[index - 1].senderId != message.senderId ||
                                        showDateHeader
                                    )

                                MessageBubble(
                                    message = message,
                                    isMine = isMine,
                                    showSenderName = showSenderName,
                                    audioPlayback = audioPlayback,
                                    onOpenImage = { url, cap -> viewingImage = url to cap },
                                    onOpenVideo = { url -> viewingVideoUrl = url },
                                    onOpenLocation = { pin -> viewingMapPin = pin },
                                    onToggleVoicePlay = { onToggleVoicePlay(message) },
                                    onSeekVoice = { fraction -> onSeekVoice(message.id, fraction) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAttachSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAttachSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp)
            ) {
                Text("Share", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    AttachmentOptionTile(
                        icon = Icons.Filled.PhotoLibrary,
                        label = stringResource(R.string.attach_photo),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        testTag = "attach_photo_button",
                        onClick = {
                            showAttachSheet = false
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    )
                    AttachmentOptionTile(
                        icon = Icons.Filled.Videocam,
                        label = stringResource(R.string.attach_video),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        testTag = "attach_video_button",
                        onClick = {
                            showAttachSheet = false
                            videoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        }
                    )
                    AttachmentOptionTile(
                        icon = Icons.Filled.LocationOn,
                        label = stringResource(R.string.attach_location),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        testTag = "attach_location_button",
                        onClick = {
                            showAttachSheet = false
                            launchLocationPicker()
                        }
                    )
                }
                Spacer(modifier = Modifier.height(28.dp))
            }
        }
    }

    if (showLocationPicker) {
        LocationPickerDialog(
            initialLat = pickerLat,
            initialLng = pickerLng,
            isLocating = isLocating,
            onRequestMyLocation = { fetchAndApplyLocation() },
            onDismiss = { showLocationPicker = false },
            onSendPin = { pin ->
                showLocationPicker = false
                onSendLocationPin(pin)
            }
        )
    }

    viewingImage?.let { (url, caption) ->
        FullScreenImageDialog(url = url, caption = caption, onDismiss = { viewingImage = null })
    }
    viewingVideoUrl?.let { url ->
        FullScreenVideoDialog(url = url, onDismiss = { viewingVideoUrl = null })
    }
    viewingMapPin?.let { pin ->
        FullScreenMapDialog(pin = pin, onDismiss = { viewingMapPin = null })
    }
}

@Composable
private fun RecordingBar(
    elapsedMs: Long,
    isCancelling: Boolean,
    modifier: Modifier = Modifier
) {
    val relayColors = LocalRelayColors.current
    val pulse = rememberInfiniteTransition(label = "rec_pulse")
    val alpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(550), RepeatMode.Reverse),
        label = "rec_alpha"
    )
    Surface(
        color = if (isCancelling) MaterialTheme.colorScheme.errorContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier.height(48.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .alpha(alpha)
                        .clip(CircleShape)
                        .background(relayColors.recordingAccent)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = formatDuration(elapsedMs),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = if (isCancelling) "Release to cancel" else stringResource(R.string.recording_cancel_hint),
                style = MaterialTheme.typography.bodySmall,
                color = if (isCancelling) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AttachmentOptionTile(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun DateSeparatorPill(label: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    isMine: Boolean,
    showSenderName: Boolean,
    audioPlayback: AudioPlaybackState,
    onOpenImage: (String, String?) -> Unit,
    onOpenVideo: (String) -> Unit,
    onOpenLocation: (LocationPin) -> Unit,
    onToggleVoicePlay: () -> Unit,
    onSeekVoice: (Float) -> Unit
) {
    val relayColors = LocalRelayColors.current
    val bubbleColor = if (isMine) relayColors.outgoingBubble else relayColors.incomingBubble
    val bubbleShape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = 18.dp,
        bottomStart = if (isMine) 18.dp else 4.dp,
        bottomEnd = if (isMine) 4.dp else 18.dp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = bubbleColor,
            shape = bubbleShape,
            tonalElevation = if (isMine) 0.dp else 1.dp,
            modifier = Modifier
                .widthIn(max = 292.dp)
                .border(
                    width = if (isMine) 0.dp else 0.5.dp,
                    color = if (isMine) Color.Transparent else MaterialTheme.colorScheme.outlineVariant,
                    shape = bubbleShape
                )
        ) {
            Column(modifier = Modifier.padding(8.dp)) {
                if (showSenderName && message.senderProfile != null) {
                    Text(
                        text = message.senderProfile.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }

                when (message.messageType) {
                    MessageType.IMAGE -> {
                        val url = message.signedMediaUrl
                        if (!url.isNullOrBlank()) {
                            AsyncImage(
                                model = url,
                                contentDescription = message.content.ifBlank { "Shared photo" },
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(4f / 3f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenImage(url, message.content) }
                            )
                        } else {
                            MediaPlaceholderBox(icon = Icons.Filled.PhotoLibrary, label = "Loading photo…")
                        }
                        if (message.content.isNotBlank() && message.content != "Photo") {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }

                    MessageType.VIDEO -> {
                        val url = message.signedMediaUrl
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 10f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f))
                                .clickable(enabled = !url.isNullOrBlank()) {
                                    url?.let(onOpenVideo)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.92f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = stringResource(R.string.cd_play),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = if (url.isNullOrBlank()) "Loading video…" else "Tap to play video",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    MessageType.AUDIO -> {
                        VoiceNoteBubbleContent(
                            messageId = message.id,
                            durationMs = message.durationMs,
                            signedUrl = message.signedMediaUrl,
                            playbackState = audioPlayback,
                            tintColor = MaterialTheme.colorScheme.primary,
                            onTogglePlay = onToggleVoicePlay,
                            onSeek = onSeekVoice
                        )
                    }

                    MessageType.LOCATION -> {
                        val pin = message.locationPin
                        if (pin != null) {
                            Column(
                                modifier = Modifier
                                    .width(240.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenLocation(pin) }
                            ) {
                                OsmMapPreview(
                                    latitude = pin.latitude,
                                    longitude = pin.longitude,
                                    zoom = 15,
                                    interactive = false,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(140.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.LocationOn,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Column {
                                        Text(
                                            text = pin.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = String.format(Locale.US, "%.4f, %.4f", pin.latitude, pin.longitude),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }

                    MessageType.TEXT -> {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = formatMessageTime(message.createdAtMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = relayColors.bubbleMeta,
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(horizontal = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun MediaPlaceholderBox(icon: ImageVector, label: String) {
    Box(
        modifier = Modifier
            .width(210.dp)
            .height(140.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(6.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
