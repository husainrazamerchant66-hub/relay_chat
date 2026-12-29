package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.AudioPlaybackState
import com.example.data.LocationPin
import com.example.data.formatDuration
import com.example.ui.theme.AvatarPalette
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

@Composable
fun UserAvatar(
    initials: String,
    seedKey: String,
    imageUrl: String? = null,
    isGroup: Boolean = false,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier
) {
    val bgColor = remember(seedKey) {
        val index = abs(seedKey.hashCode()) % AvatarPalette.size
        AvatarPalette[index]
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bgColor),
        contentAlignment = Alignment.Center
    ) {
        if (isGroup && (imageUrl.isNullOrBlank() || !imageUrl.startsWith("https://"))) {
            Icon(
                imageVector = Icons.Filled.Group,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(size * 0.52f)
            )
        } else {
            Text(
                text = initials.take(2).uppercase(),
                style = if (size >= 44.dp) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        }
        if (!imageUrl.isNullOrBlank() && imageUrl.startsWith("https://")) {
            val context = LocalContext.current
            val request = remember(imageUrl) {
                ImageRequest.Builder(context)
                    .data(imageUrl)
                    .crossfade(true)
                    .memoryCacheKey(imageUrl)
                    .diskCacheKey(imageUrl)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun UnreadBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    val text = if (count > 99) "99+" else count.toString()
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimary,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun VoiceNoteBubbleContent(
    messageId: String,
    durationMs: Long?,
    signedUrl: String?,
    playbackState: AudioPlaybackState,
    tintColor: Color,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val isActive = playbackState.activeMessageId == messageId
    val isPlaying = isActive && playbackState.isPlaying
    val isBuffering = isActive && playbackState.isBuffering
    val totalMs = if (isActive && playbackState.durationMs > 0) {
        playbackState.durationMs.toLong()
    } else {
        (durationMs ?: 0L).coerceAtLeast(0L)
    }
    val progress = if (isActive && playbackState.durationMs > 0) {
        (playbackState.positionMs.toFloat() / playbackState.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Row(
        modifier = modifier.width(228.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onTogglePlay,
            enabled = !signedUrl.isNullOrBlank(),
            modifier = Modifier.testTag("voice_play_button")
        ) {
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = tintColor
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(tintColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(if (isPlaying) R.string.cd_pause else R.string.cd_play),
                        tint = tintColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Slider(
                value = progress,
                onValueChange = { if (isActive) onSeek(it) },
                enabled = isActive,
                colors = SliderDefaults.colors(
                    thumbColor = tintColor,
                    activeTrackColor = tintColor,
                    inactiveTrackColor = tintColor.copy(alpha = 0.28f),
                    disabledThumbColor = tintColor.copy(alpha = 0.7f),
                    disabledActiveTrackColor = tintColor.copy(alpha = 0.5f),
                    disabledInactiveTrackColor = tintColor.copy(alpha = 0.24f)
                ),
                modifier = Modifier.height(28.dp)
            )
            Text(
                text = if (isActive && playbackState.positionMs > 0) {
                    "${formatDuration(playbackState.positionMs.toLong())} / ${formatDuration(totalMs)}"
                } else {
                    if (totalMs > 0) formatDuration(totalMs) else "Voice note"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Native Compose free OpenStreetMap tile preview using HTTPS tile.openstreetmap.org tiles.
 * Avoids WebView attack surface and supports smooth pan/zoom when interactive = true.
 */
@Composable
fun OsmMapPreview(
    latitude: Double,
    longitude: Double,
    zoom: Int = 15,
    interactive: Boolean = false,
    onCenterChanged: ((Double, Double) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val tileSizePx = with(density) { 180.dp.toPx() }
    val clampedZoom = zoom.coerceIn(3, 18)

    val centerTileX = lonToTileX(longitude, clampedZoom)
    val centerTileY = latToTileY(latitude, clampedZoom)
    val baseTileX = floor(centerTileX).toInt()
    val baseTileY = floor(centerTileY).toInt()
    val fracX = centerTileX - baseTileX
    val fracY = centerTileY - baseTileY
    val maxTileIndex = (1 shl clampedZoom) - 1

    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .let { base ->
                if (interactive && onCenterChanged != null) {
                    base.pointerInput(clampedZoom, latitude, longitude) {
                        var currentLat = latitude
                        var currentLng = longitude
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val n = 2.0.pow(clampedZoom.toDouble())
                            val curX = lonToTileX(currentLng, clampedZoom) - dragAmount.x / tileSizePx
                            val curY = latToTileY(currentLat, clampedZoom) - dragAmount.y / tileSizePx
                            val newLng = (curX / n * 360.0 - 180.0).coerceIn(-179.99, 179.99)
                            val latRad = atan(sinh(PI * (1.0 - 2.0 * curY / n)))
                            val newLat = Math.toDegrees(latRad).coerceIn(-85.0, 85.0)
                            currentLat = newLat
                            currentLng = newLng
                            onCenterChanged(newLat, newLng)
                        }
                    }
                } else base
            }
    ) {
        val halfW = with(density) { maxWidth.toPx() / 2f }
        val halfH = with(density) { maxHeight.toPx() / 2f }
        val range = if (interactive) 2 else 1

        for (dy in -range..range) {
            for (dx in -range..range) {
                val tx = ((baseTileX + dx) % (maxTileIndex + 1) + (maxTileIndex + 1)) % (maxTileIndex + 1)
                val ty = baseTileY + dy
                if (ty in 0..maxTileIndex) {
                    val leftPx = halfW + (dx - fracX) * tileSizePx
                    val topPx = halfH + (dy - fracY) * tileSizePx
                    val tileUrl = "https://tile.openstreetmap.org/$clampedZoom/$tx/$ty.png"
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(tileUrl)
                            .setHeader("User-Agent", "RelayChatAndroid/1.0 (OpenStreetMap preview)")
                            .crossfade(true)
                            .build(),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
                            .size(181.dp)
                    )
                }
            }
        }

        // Center coral location pin
        Icon(
            imageVector = Icons.Filled.LocationOn,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-16).dp)
                .size(38.dp)
        )

        // Subtle OpenStreetMap attribution pill
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
        ) {
            Text(
                text = stringResource(R.string.osm_attribution),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

private fun lonToTileX(lon: Double, zoom: Int): Double {
    return (lon + 180.0) / 360.0 * (1 shl zoom)
}

private fun latToTileY(lat: Double, zoom: Int): Double {
    val latRad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
    return (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * (1 shl zoom)
}

@Composable
fun LocationPickerDialog(
    initialLat: Double,
    initialLng: Double,
    isLocating: Boolean,
    onRequestMyLocation: () -> Unit,
    onDismiss: () -> Unit,
    onSendPin: (LocationPin) -> Unit
) {
    var selectedLat by remember(initialLat) { mutableDoubleStateOf(initialLat) }
    var selectedLng by remember(initialLng) { mutableDoubleStateOf(initialLng) }
    var zoom by remember { mutableIntStateOf(15) }
    var label by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.share_location_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.cd_close)
                        )
                    }
                }

                Text(
                    text = "Drag the map to position the pin on OpenStreetMap.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(280.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                ) {
                    OsmMapPreview(
                        latitude = selectedLat,
                        longitude = selectedLng,
                        zoom = zoom,
                        interactive = true,
                        onCenterChanged = { lat, lng ->
                            selectedLat = lat
                            selectedLng = lng
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    Column(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilledIconButton(
                            onClick = { zoom = (zoom + 1).coerceAtMost(18) },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                            )
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.cd_zoom_in))
                        }
                        FilledIconButton(
                            onClick = { zoom = (zoom - 1).coerceAtLeast(3) },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                            )
                        ) {
                            Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.cd_zoom_out))
                        }
                    }

                    FilledIconButton(
                        onClick = onRequestMyLocation,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                            contentColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                            .testTag("use_current_location_button")
                    ) {
                        if (isLocating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                Icons.Filled.MyLocation,
                                contentDescription = stringResource(R.string.use_current_location)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = String.format(Locale.US, "%.5f, %.5f", selectedLat, selectedLng),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(80) },
                    label = { Text("Place label (optional)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onSendPin(
                                LocationPin(
                                    latitude = selectedLat,
                                    longitude = selectedLng,
                                    label = label.trim().ifEmpty { "Shared location" }
                                )
                            )
                        },
                        modifier = Modifier.testTag("send_location_pin_button")
                    ) {
                        Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.send_location_pin))
                    }
                }
            }
        }
    }
}

@Composable
fun FullScreenMapDialog(pin: LocationPin, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var zoom by remember { mutableIntStateOf(16) }
    var lat by remember(pin) { mutableDoubleStateOf(pin.latitude) }
    var lng by remember(pin) { mutableDoubleStateOf(pin.longitude) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_close))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pin.label,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = String.format(Locale.US, "%.5f, %.5f", pin.latitude, pin.longitude),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = {
                            if (LocationPin.isValidCoordinate(pin.latitude, pin.longitude)) {
                                val uri = Uri.parse(
                                    String.format(
                                        Locale.US,
                                        "geo:%.6f,%.6f?q=%.6f,%.6f(%s)",
                                        pin.latitude,
                                        pin.longitude,
                                        pin.latitude,
                                        pin.longitude,
                                        Uri.encode(pin.label)
                                    )
                                )
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                }
                            }
                        }
                    ) {
                        Text(stringResource(R.string.open_in_maps))
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    OsmMapPreview(
                        latitude = lat,
                        longitude = lng,
                        zoom = zoom,
                        interactive = true,
                        onCenterChanged = { newLat, newLng ->
                            lat = newLat
                            lng = newLng
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 44.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledIconButton(
                            onClick = { zoom = (zoom + 1).coerceAtMost(18) },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.cd_zoom_in))
                        }
                        FilledIconButton(
                            onClick = { zoom = (zoom - 1).coerceAtLeast(3) },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        ) {
                            Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.cd_zoom_out))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FullScreenImageDialog(url: String, caption: String?, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(onClick = onDismiss)
        ) {
            AsyncImage(
                model = url,
                contentDescription = caption ?: "Photo preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.cd_close),
                    tint = Color.White
                )
            }
            if (!caption.isNullOrBlank() && caption != "Photo") {
                Text(
                    text = caption,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 20.dp, vertical = 32.dp)
                )
            }
        }
    }
}

@Composable
fun FullScreenVideoDialog(url: String, onDismiss: () -> Unit) {
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            videoViewRef?.stopPlayback()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val controller = MediaController(ctx)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setVideoURI(Uri.parse(url))
                        setOnPreparedListener { mp ->
                            mp.isLooping = false
                            start()
                        }
                        videoViewRef = this
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.cd_close),
                    tint = Color.White
                )
            }
        }
    }
}

@Composable
fun ChatWallpaperPattern(dotColor: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val step = 34.dp.toPx()
        var y = step / 2f
        var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) step / 2f else step
            while (x < size.width) {
                drawCircle(
                    color = dotColor,
                    radius = 1.6.dp.toPx(),
                    center = Offset(x, y)
                )
                x += step
            }
            y += step
            row++
        }
    }
}
