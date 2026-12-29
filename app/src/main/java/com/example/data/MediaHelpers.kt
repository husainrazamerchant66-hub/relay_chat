package com.example.data

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.resume

data class PickedMedia(
    val bytes: ByteArray,
    val filename: String,
    val mimeType: String,
    val messageType: MessageType
)

suspend fun readMediaFromUri(
    context: Context,
    uri: Uri,
    maxBytes: Int = 25 * 1024 * 1024
): Result<PickedMedia> = withContext(Dispatchers.IO) {
    runCatching {
        val resolver = context.contentResolver
        val rawMime = resolver.getType(uri).orEmpty().lowercase(Locale.US)
        val isVideo = rawMime.startsWith("video/")
        val mimeType = when {
            rawMime.isNotBlank() -> rawMime
            isVideo -> "video/mp4"
            else -> "image/jpeg"
        }
        val ext = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mimeType)
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9]{1,8}")) }
            ?: if (isVideo) "mp4" else "jpg"

        val input = resolver.openInputStream(uri)
            ?: error("Unable to open selected media file.")

        val buffer = java.io.ByteArrayOutputStream()
        input.use { stream ->
            val chunk = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(chunk)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    error("File is too large (max ${maxBytes / (1024 * 1024)} MB).")
                }
                buffer.write(chunk, 0, read)
            }
        }
        val bytes = buffer.toByteArray()
        if (bytes.isEmpty()) error("Selected media file is empty.")

        val prefix = if (isVideo) "vid" else "img"
        val filename = "${prefix}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$ext"
        PickedMedia(
            bytes = bytes,
            filename = filename,
            mimeType = mimeType,
            messageType = if (isVideo) MessageType.VIDEO else MessageType.IMAGE
        )
    }
}

class VoiceNoteRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAtMs: Long = 0L

    fun start(): Result<Unit> = runCatching {
        stopAndDiscard()
        val file = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mr.setAudioSamplingRate(44100)
        mr.setAudioEncodingBitRate(96000)
        mr.setOutputFile(file.absolutePath)
        mr.prepare()
        mr.start()
        recorder = mr
        outputFile = file
        startedAtMs = System.currentTimeMillis()
    }

    fun stopAndRead(): Pair<File, Long>? {
        val mr = recorder ?: return null
        val file = outputFile
        val elapsed = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
        recorder = null
        outputFile = null
        return try {
            mr.stop()
            mr.release()
            if (file != null && file.exists() && elapsed >= 450L && file.length() > 1024L) {
                file to elapsed
            } else {
                file?.delete()
                null
            }
        } catch (_: Exception) {
            runCatching { mr.release() }
            file?.delete()
            null
        }
    }

    fun stopAndDiscard() {
        val mr = recorder
        val file = outputFile
        recorder = null
        outputFile = null
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.release() }
        }
        file?.delete()
    }
}

data class AudioPlaybackState(
    val activeMessageId: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0
)

class VoiceNotePlayer {
    private var mediaPlayer: MediaPlayer? = null
    private val _state = MutableStateFlow(AudioPlaybackState())
    val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    fun toggle(messageId: String, signedUrl: String) {
        val current = _state.value
        val existing = mediaPlayer
        if (current.activeMessageId == messageId && existing != null) {
            if (existing.isPlaying) {
                existing.pause()
                _state.value = current.copy(isPlaying = false, positionMs = existing.currentPosition)
            } else {
                existing.start()
                _state.value = current.copy(isPlaying = true)
            }
            return
        }

        release()
        _state.value = AudioPlaybackState(activeMessageId = messageId, isBuffering = true)
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(signedUrl)
                setOnPreparedListener { player ->
                    player.start()
                    _state.value = AudioPlaybackState(
                        activeMessageId = messageId,
                        isPlaying = true,
                        isBuffering = false,
                        positionMs = 0,
                        durationMs = player.duration.coerceAtLeast(1)
                    )
                }
                setOnCompletionListener {
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        positionMs = 0
                    )
                    it.seekTo(0)
                }
                setOnErrorListener { _, _, _ ->
                    release()
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (_: Exception) {
            release()
        }
    }

    fun seekTo(messageId: String, fraction: Float) {
        val mp = mediaPlayer ?: return
        if (_state.value.activeMessageId != messageId) return
        val duration = mp.duration.coerceAtLeast(1)
        val target = (duration * fraction.coerceIn(0f, 1f)).toInt()
        runCatching { mp.seekTo(target) }
        _state.value = _state.value.copy(positionMs = target)
    }

    fun pollPosition() {
        val mp = mediaPlayer ?: return
        val current = _state.value
        if (current.isPlaying) {
            val pos = runCatching { mp.currentPosition }.getOrDefault(current.positionMs)
            val dur = runCatching { mp.duration }.getOrDefault(current.durationMs).coerceAtLeast(1)
            _state.value = current.copy(positionMs = pos, durationMs = dur)
        }
    }

    fun release() {
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        _state.value = AudioPlaybackState()
    }
}

@Suppress("MissingPermission")
suspend fun fetchCurrentDeviceLocation(context: Context): Location? {
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        ?: return null

    // Try last known location first for instant responsiveness.
    val providers = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        LocationManager.PASSIVE_PROVIDER
    )
    val bestLastKnown = providers
        .mapNotNull { provider ->
            runCatching {
                if (manager.isProviderEnabled(provider)) manager.getLastKnownLocation(provider) else null
            }.getOrNull()
        }
        .maxByOrNull { it.time }

    val freshEnough = bestLastKnown != null &&
        (System.currentTimeMillis() - bestLastKnown.time) < 2 * 60 * 1000L
    if (freshEnough) return bestLastKnown

    val activeProvider = providers.firstOrNull { provider ->
        runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
    } ?: return bestLastKnown

    val live = withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine<Location?> { cont ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                runCatching {
                    manager.getCurrentLocation(
                        activeProvider,
                        signal,
                        Executors.newSingleThreadExecutor()
                    ) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        manager.removeUpdates(this)
                        if (cont.isActive) cont.resume(location)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                    override fun onProviderEnabled(provider: String) = Unit
                    override fun onProviderDisabled(provider: String) = Unit
                }
                cont.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
                runCatching {
                    manager.requestSingleUpdate(activeProvider, listener, Looper.getMainLooper())
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }
    return live ?: bestLastKnown
}

fun nowIsoUtc(): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
    sdf.timeZone = TimeZone.getTimeZone("UTC")
    return sdf.format(Date())
}

fun parseIsoToMillis(iso: String?): Long {
    if (iso.isNullOrBlank()) return 0L
    val normalized = iso
        .replace(" ", "T")
        .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
        .let { value ->
            val dotIdx = value.indexOf('.')
            if (dotIdx >= 0) {
                val endIdx = value.indexOfAny(charArrayOf('Z', '+', '-'), dotIdx)
                if (endIdx > dotIdx) {
                    val frac = value.substring(dotIdx + 1, endIdx).take(3).padEnd(3, '0')
                    value.substring(0, dotIdx + 1) + frac + value.substring(endIdx)
                } else value
            } else value
        }

    val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
        "yyyy-MM-dd'T'HH:mm:ssZ",
        "yyyy-MM-dd'T'HH:mm:ss"
    )
    for (pattern in patterns) {
        val sdf = SimpleDateFormat(pattern, Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        val parsed = runCatching { sdf.parse(normalized)?.time }.getOrNull()
        if (parsed != null) return parsed
    }
    return 0L
}

fun formatDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

fun formatChatTimestamp(millis: Long): String {
    if (millis <= 0L) return ""
    val now = Calendar.getInstance()
    val msg = Calendar.getInstance().apply { timeInMillis = millis }
    return when {
        now.get(Calendar.YEAR) == msg.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == msg.get(Calendar.DAY_OF_YEAR) ->
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))
        now.get(Calendar.YEAR) == msg.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - msg.get(Calendar.DAY_OF_YEAR) == 1 ->
            "Yesterday"
        now.timeInMillis - millis < 6L * 24 * 60 * 60 * 1000 ->
            SimpleDateFormat("EEE", Locale.getDefault()).format(Date(millis))
        else ->
            SimpleDateFormat("MM/dd/yy", Locale.getDefault()).format(Date(millis))
    }
}

fun formatMessageTime(millis: Long): String {
    if (millis <= 0L) return ""
    return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))
}

fun formatDateSeparator(millis: Long): String {
    if (millis <= 0L) return "Today"
    val now = Calendar.getInstance()
    val msg = Calendar.getInstance().apply { timeInMillis = millis }
    return when {
        now.get(Calendar.YEAR) == msg.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == msg.get(Calendar.DAY_OF_YEAR) -> "Today"
        now.get(Calendar.YEAR) == msg.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - msg.get(Calendar.DAY_OF_YEAR) == 1 -> "Yesterday"
        now.get(Calendar.YEAR) == msg.get(Calendar.YEAR) ->
            SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(millis))
        else ->
            SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(millis))
    }
}

fun isSameDay(aMillis: Long, bMillis: Long): Boolean {
    val a = Calendar.getInstance().apply { timeInMillis = aMillis }
    val b = Calendar.getInstance().apply { timeInMillis = bMillis }
    return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}
