package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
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
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.example.data.CallType
import com.example.data.ChatMessage
import com.example.data.ChatSummary
import com.example.data.LocationPin
import com.example.data.MessageType
import com.example.data.VoiceNoteRecorder
import com.example.data.createCameraCaptureUri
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

private enum class CameraCaptureMode { PHOTO, VIDEO }

private class CaptureVideoWithLimits(
    private val maxDurationSeconds: Int = 30,
    private val videoQuality: Int = 0
) : ActivityResultContracts.CaptureVideo() {
    override fun createIntent(context: Context, input: Uri): Intent {
        return super.createIntent(context, input).apply {
            putExtra(MediaStore.EXTRA_VIDEO_QUALITY, videoQuality)
            putExtra(MediaStore.EXTRA_DURATION_LIMIT, maxDurationSeconds)
        }
    }
}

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
    onSendMediaUri: (uri: Uri, forceVideo: Boolean?, cleanupFile: File?) -> Unit,
    onCancelUpload: (String) -> Unit,
    onSendVoiceNote: (File, Long) -> Unit,
    onSendLocationPin: (LocationPin) -> Unit,
    onToggleVoicePlay: (ChatMessage) -> Unit,
    onSeekVoice: (String, Float) -> Unit,
    onStartCall: (CallType) -> Unit,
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
    var showCameraSheet by remember { mutableStateOf(false) }
    var localHintBanner by remember { mutableStateOf<String?>(null) }

    // Camera capture pending file & URI
    var pendingCaptureFile by remember { mutableStateOf<File?>(null) }
    var pendingCaptureUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraMode by remember { mutableStateOf<CameraCaptureMode?>(null) }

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
        if (uri != null) onSendMediaUri(uri, false, null)
    }
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onSendMediaUri(uri, true, null)
    }

    // Camera capture launchers (FileProvider in cacheDir)
    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingCaptureFile
        val uri = pendingCaptureUri
        pendingCaptureFile = null
        pendingCaptureUri = null
        if (success && uri != null && file != null && file.exists() && file.length() > 0L) {
            onSendMediaUri(uri, false, file)
        } else {
            file?.delete()
        }
    }

    val captureVideoLauncher = rememberLauncherForActivityResult(
        contract = CaptureVideoWithLimits(maxDurationSeconds = 30, videoQuality = 0)
    ) { success ->
        val file = pendingCaptureFile
        val uri = pendingCaptureUri
        pendingCaptureFile = null
        pendingCaptureUri = null
        if (success && uri != null && file != null && file.exists() && file.length() > 0L) {
            onSendMediaUri(uri, true, file)
        } else {
            file?.delete()
        }
    }

    fun launchCamera(mode: CameraCaptureMode) {
        runCatching {
            val (file, uri) = createCameraCaptureUri(context, isVideo = mode == CameraCaptureMode.VIDEO)
            pendingCaptureFile = file
            pendingCaptureUri = uri
            when (mode) {
                CameraCaptureMode.PHOTO -> takePictureLauncher.launch(uri)
                CameraCaptureMode.VIDEO -> captureVideoLauncher.launch(uri)
            }
        }.onFailure { err ->
            pendingCaptureFile?.delete()
            pendingCaptureFile = null
            pendingCaptureUri = null
            localHintBanner = err.message ?: "Unable to open camera on this device."
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val mode = pendingCameraMode
        pendingCameraMode = null
        if (granted && mode != null) {
            launchCamera(mode)
        } else if (!granted) {
            localHintBanner = "Camera permission is needed to take photos or record videos."
        }
    }

    fun requestCameraAndLaunch(mode: CameraCaptureMode) {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchCamera(mode)
        } else {
            pendingCameraMode = mode
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Call permissions (RECORD_AUDIO + CAMERA)
    var pendingCallType by remember { mutableStateOf<CallType?>(null) }
    val callPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val requested = pendingCallType
        pendingCallType = null
        if (requested == null) return@rememberLauncherForActivityResult
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camGranted = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        if (micGranted && (requested == CallType.AUDIO || camGranted)) {
            onStartCall(requested)
        } else {
            localHintBanner = context.getString(R.string.call_permissions_required)
        }
    }

    fun requestPermissionsAndStartCall(callType: CallType) {
        val micGranted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val camGranted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (micGranted && camGranted) {
            onStartCall(callType)
        } else {
            pendingCallType = callType
            callPermissionsLauncher.launch(
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            )
        }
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
                            size = 36.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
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
                        onClick = { requestPermissionsAndStartCall(CallType.AUDIO) },
                        modifier = Modifier.testTag("start_audio_call_button")
                    ) {
                        Icon(
                            Icons.Filled.Call,
                            contentDescription = stringResource(R.string.cd_audio_call),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = { requestPermissionsAndStartCall(CallType.VIDEO) },
                        modifier = Modifier.testTag("start_video_call_button")
                    ) {
                        Icon(
                            Icons.Filled.Videocam,
                            contentDescription = stringResource(R.string.cd_video_call),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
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
                                    onSeekVoice = { fraction -> onSeekVoice(message.id, fraction) },
                                    onCancelUpload = { onCancelUpload(message.id) }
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
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Share",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    AttachmentOptionTile(
                        icon = Icons.Filled.CameraAlt,
                        label = stringResource(R.string.attach_camera),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        testTag = "attach_camera_button",
                        onClick = {
                            showAttachSheet = false
                            showCameraSheet = true
                        }
                    )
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

    if (showCameraSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCameraSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp)
            ) {
                Text(
                    text = stringResource(R.string.camera_chooser_title),
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            showCameraSheet = false
                            requestCameraAndLaunch(CameraCaptureMode.PHOTO)
                        }
                        .padding(vertical = 12.dp, horizontal = 8.dp)
                        .testTag("camera_take_photo_button"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PhotoCamera,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.camera_take_photo),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Resized & compressed for fast sending",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            showCameraSheet = false
                            requestCameraAndLaunch(CameraCaptureMode.VIDEO)
                        }
                        .padding(vertical = 12.dp, horizontal = 8.dp)
                        .testTag("camera_record_video_button"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Videocam,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.camera_record_video),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Compact quality · up to 25 MB",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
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
            .padding(horizontal = 8.dp, vertical = 10.dp)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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
    onSeekVoice: (Float) -> Unit,
    onCancelUpload: () -> Unit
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
                        val displayModel = message.localPreviewUri?.takeIf { message.isPending }
                            ?: message.signedMediaUrl
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(4f / 3f)
                                .clip(RoundedCornerShape(12.dp))
                        ) {
                            if (!displayModel.isNullOrBlank()) {
                                AsyncImage(
                                    model = displayModel,
                                    contentDescription = message.content.ifBlank { "Shared photo" },
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clickable(enabled = !message.isPending && !message.signedMediaUrl.isNullOrBlank()) {
                                            message.signedMediaUrl?.let { onOpenImage(it, message.content) }
                                        }
                                )
                            } else {
                                MediaPlaceholderBox(icon = Icons.Filled.PhotoLibrary, label = "Loading photo…")
                            }

                            if (message.isPending) {
                                UploadProgressOverlay(
                                    progress = message.uploadProgress,
                                    isCompressing = message.isCompressing,
                                    onCancel = onCancelUpload
                                )
                            }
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
                                .clickable(enabled = !message.isPending && !url.isNullOrBlank()) {
                                    url?.let(onOpenVideo)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (message.isPending) {
                                UploadProgressOverlay(
                                    progress = message.uploadProgress,
                                    isCompressing = message.isCompressing,
                                    onCancel = onCancelUpload
                                )
                            } else {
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
                    }

                    MessageType.AUDIO -> {
                        if (message.isPending) {
                            val pct = ((message.uploadProgress ?: 0f) * 100f).toInt().coerceIn(0, 100)
                            Row(
                                modifier = Modifier.width(228.dp).padding(horizontal = 4.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(
                                        progress = { (message.uploadProgress ?: 0f).coerceIn(0f, 1f) },
                                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                        modifier = Modifier.size(46.dp),
                                        strokeWidth = 3.dp
                                    )
                                    IconButton(
                                        onClick = onCancelUpload,
                                        modifier = Modifier.testTag("cancel_upload_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = stringResource(R.string.cd_cancel_upload),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "Uploading voice note…",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "$pct%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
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
private fun UploadProgressOverlay(
    progress: Float?,
    isCompressing: Boolean,
    onCancel: () -> Unit
) {
    val pct = ((progress ?: 0f) * 100f).toInt().coerceIn(0, 100)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                if (isCompressing || progress == null || progress <= 0.01f) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(52.dp)
                    )
                } else {
                    CircularProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.25f),
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(52.dp)
                    )
                }
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("cancel_upload_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_cancel_upload),
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isCompressing) stringResource(R.string.compressing_photo) else "$pct%",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold
            )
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
