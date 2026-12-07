package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.audio.PhoneAudioStreamService
import com.example.data.LinkLocalPrefs
import com.example.model.LinkScreen
import com.example.model.LinkUiState
import com.example.model.PrototypeStateMode
import com.example.ui.components.GradientLevelSlider
import com.example.ui.components.LinkSurfaceCard
import com.example.ui.components.SectionHeaderRow
import com.example.ui.components.StateFeedbackBanner
import com.example.ui.theme.LocalLinkPalette
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusError
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt

@Composable
fun MediaScreen(
    uiState: LinkUiState,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Int) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onStepVolume: (Float) -> Unit = {},
    onToggleMute: () -> Unit,
    onToggleBluetoothAudio: () -> Unit = {},
    onRefreshAudioState: () -> Unit = {},
    onSwitchSource: (String, String) -> Unit,
    onToggleConnection: () -> Unit,
    onRestoreSampleData: () -> Unit,
    onNavigateToScreen: (LinkScreen) -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalLinkPalette.current
    val context = LocalContext.current
    val isPhoneStreaming by PhoneAudioStreamService.isStreaming.collectAsState()
    val streamStatusText by PhoneAudioStreamService.statusText.collectAsState()
    val media = uiState.mediaState
    val isLanConnected = uiState.stateMode == PrototypeStateMode.CONNECTED

    LaunchedEffect(isLanConnected) {
        if (isLanConnected) {
            onRefreshAudioState()
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val host = LinkLocalPrefs(context).loadPairedHost()
            if (host != null) {
                val svcIntent = Intent(context, PhoneAudioStreamService::class.java).apply {
                    action = PhoneAudioStreamService.ACTION_START
                    putExtra(PhoneAudioStreamService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(PhoneAudioStreamService.EXTRA_RESULT_DATA, result.data)
                    putExtra(PhoneAudioStreamService.EXTRA_HOST_IP, host.host)
                    putExtra(PhoneAudioStreamService.EXTRA_SESSION_KEY_HEX, host.sessionKeyHex)
                }
                ContextCompat.startForegroundService(context, svcIntent)
            }
        }
    }

    val recordPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val mp = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mp.createScreenCaptureIntent())
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("media_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            StateFeedbackBanner(
                stateMode = uiState.stateMode,
                bannerMessage = uiState.statusBannerMessage,
                onReconnect = onToggleConnection,
                onRestoreSampleData = onRestoreSampleData,
                onOpenSecurity = { onNavigateToScreen(LinkScreen.SECURITY) },
                onDismissMessage = onDismissBanner
            )
        }

        // 1. Wi-Fi Phone Audio Streaming Card
        item {
            LinkSurfaceCard(
                useSubtleGradientGlow = true,
                borderColor = if (isPhoneStreaming) StatusConnected else palette.primary.copy(alpha = 0.45f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isPhoneStreaming) "LIVE: Wi-Fi Phone Audio → Laptop" else "Wi-Fi Audio Stream (Low-Latency)",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (streamStatusText.isNotBlank()) {
                                streamStatusText
                            } else {
                                "Streams uncompressed PCM over Wi-Fi (great for video lip-sync)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isPhoneStreaming) StatusConnected else TextSecondary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isPhoneStreaming) StatusConnected.copy(alpha = 0.18f) else palette.surfaceElevated,
                        border = BorderStroke(1.dp, if (isPhoneStreaming) StatusConnected else palette.border)
                    ) {
                        Text(
                            text = if (isPhoneStreaming) "● LIVE" else "○ IDLE",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isPhoneStreaming) StatusConnected else TextMuted,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (isPhoneStreaming) {
                            val stopIntent = Intent(context, PhoneAudioStreamService::class.java).apply {
                                action = PhoneAudioStreamService.ACTION_STOP
                            }
                            context.startService(stopIntent)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val hasAudio = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasAudio) {
                                val mp = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                projectionLauncher.launch(mp.createScreenCaptureIntent())
                            } else {
                                recordPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    enabled = isLanConnected || isPhoneStreaming,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isPhoneStreaming) StatusError else palette.surfaceElevated
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .border(1.dp, palette.primary.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .testTag("media_stream_phone_audio_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Headphones,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isPhoneStreaming) "Stop Wi-Fi Audio Stream" else "Stream via Wi-Fi → Laptop",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 2. Bluetooth Phone Audio Speaker Card (directly under Wi-Fi Audio!)
        item {
            val btConnected = media.btAudioConnected
            LinkSurfaceCard(
                useSubtleGradientGlow = btConnected,
                borderColor = if (btConnected) StatusConnected else palette.secondary.copy(alpha = 0.55f),
                modifier = Modifier.testTag("media_bluetooth_speaker_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (btConnected) StatusConnected.copy(alpha = 0.2f)
                                    else palette.secondary.copy(alpha = 0.16f)
                                )
                        ) {
                            Icon(
                                imageVector = if (btConnected) Icons.Default.BluetoothAudio else Icons.Default.Bluetooth,
                                contentDescription = null,
                                tint = if (btConnected) StatusConnected else palette.secondary,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Bluetooth Speaker Mode",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = media.btAudioStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (btConnected) StatusConnected else TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (btConnected) StatusConnected.copy(alpha = 0.18f) else palette.surfaceElevated,
                            border = BorderStroke(1.dp, if (btConnected) StatusConnected else palette.border)
                        ) {
                            Text(
                                text = if (btConnected) "● CONNECTED" else "○ OFFLINE",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (btConnected) StatusConnected else TextSecondary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }

                        IconButton(
                            onClick = onRefreshAudioState,
                            enabled = isLanConnected,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.surfaceElevated)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh Bluetooth Status",
                                tint = TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = onToggleBluetoothAudio,
                    enabled = isLanConnected,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (btConnected) StatusError else palette.primary
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .testTag("media_toggle_bt_audio_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.BluetoothAudio,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (btConnected) {
                            "Disconnect Bluetooth Speaker (${media.btAudioDeviceName.ifBlank { "Phone" }})"
                        } else {
                            "Connect Phone Audio via Bluetooth"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // 3. Precision Master Laptop Sound & Volume Control Deck (Always accessible!)
        item {
            LinkSurfaceCard(
                useSubtleGradientGlow = true,
                borderColor = palette.primary.copy(alpha = 0.55f),
                modifier = Modifier.testTag("media_master_sound_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "LAPTOP MASTER SOUND",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = media.audioOutputDevice,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Text(
                        text = if (media.isMuted) "MUTED" else "${(media.volumeLevel * 100).roundToInt()}%",
                        style = MaterialTheme.typography.headlineMedium,
                        color = if (media.isMuted) StatusError else palette.secondary,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Smooth 0-100% Volume Slider
                GradientLevelSlider(
                    label = stringResource(R.string.media_volume_label),
                    valueText = if (media.isMuted) "0% (Muted)" else "${(media.volumeLevel * 100).roundToInt()}%",
                    progress = if (media.isMuted) 0f else media.volumeLevel,
                    onProgressChange = onVolumeChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("media_volume_slider")
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Tactile Fine Step Buttons: -10% | -5% | Mute | +5% | +10%
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    VolumeStepButton(label = "-10%", onClick = { onStepVolume(-0.10f) }, modifier = Modifier.weight(1f))
                    VolumeStepButton(label = "-5%", onClick = { onStepVolume(-0.05f) }, modifier = Modifier.weight(1f))

                    Button(
                        onClick = onToggleMute,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (media.isMuted) StatusError else palette.surfaceElevated
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.25f)
                            .height(42.dp)
                            .border(1.dp, if (media.isMuted) StatusError else palette.border, RoundedCornerShape(12.dp))
                            .testTag("media_mute_button")
                    ) {
                        Icon(
                            imageVector = if (media.isMuted) {
                                Icons.AutoMirrored.Filled.VolumeOff
                            } else {
                                Icons.AutoMirrored.Filled.VolumeUp
                            },
                            contentDescription = "Mute",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (media.isMuted) "Unmute" else "Mute",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                    }

                    VolumeStepButton(label = "+5%", onClick = { onStepVolume(0.05f) }, modifier = Modifier.weight(1f))
                    VolumeStepButton(label = "+10%", onClick = { onStepVolume(0.10f) }, modifier = Modifier.weight(1f))
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 1-Tap Volume Presets: 25% | 50% | 75% | 100%
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0.25f to "25%", 0.50f to "50%", 0.75f to "75%", 1.0f to "100%").forEach { (lvl, lbl) ->
                        val active = !media.isMuted && kotlin.math.abs(media.volumeLevel - lvl) < 0.03f
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (active) palette.primary.copy(alpha = 0.25f) else palette.surfaceElevated,
                            border = BorderStroke(1.dp, if (active) palette.primary else palette.border),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onVolumeChange(lvl) }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 7.dp)
                            ) {
                                Text(
                                    text = lbl,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (active) palette.secondary else TextSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Global PC Media Transport Controls (Play/Pause, Previous, Next + Equalizer)
        item {
            LinkSurfaceCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("media_player_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "PC MEDIA TRANSPORT KEYS",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "YouTube Music • Spotify • VLC • Browser",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = palette.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Equalizer Visualizer
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                ) {
                    val barCount = 22
                    val spacing = 6.dp.toPx()
                    val barWidth = (size.width - spacing * (barCount - 1)) / barCount
                    val pattern = listOf(0.35f, 0.55f, 0.8f, 0.45f, 0.95f, 0.65f, 0.4f, 0.85f, 0.5f, 0.72f, 0.38f)
                    for (i in 0 until barCount) {
                        val baseRatio = pattern[i % pattern.size]
                        val ratio = if (media.isPlaying || media.btAudioConnected) baseRatio else 0.2f
                        val h = size.height * ratio
                        drawRoundRect(
                            brush = Brush.verticalGradient(listOf(palette.secondary, palette.primary)),
                            topLeft = Offset(x = i * (barWidth + spacing), y = size.height - h),
                            size = Size(barWidth, h),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Transport Buttons: Previous / Play-Pause / Next
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onSkipPrevious,
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.surfaceElevated)
                            .border(1.dp, palette.border, RoundedCornerShape(18.dp))
                            .testTag("media_prev_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "Previous Track",
                            tint = TextPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    IconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(palette.primaryGradient)
                            .testTag("media_play_pause_button")
                    ) {
                        Icon(
                            imageVector = if (media.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (media.isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                    }

                    IconButton(
                        onClick = onSkipNext,
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.surfaceElevated)
                            .border(1.dp, palette.border, RoundedCornerShape(18.dp))
                            .testTag("media_next_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Next Track",
                            tint = TextPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun VolumeStepButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalLinkPalette.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = palette.surfaceElevated,
        border = BorderStroke(1.dp, palette.border),
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
