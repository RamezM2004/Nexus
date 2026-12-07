package com.example.audio

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.LanProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Captures internal Android playback audio (YouTube Music, Spotify, YouTube, etc.)
 * via MediaProjection + AudioPlaybackCapture (Android 10+) and streams 48kHz stereo PCM
 * over local Wi-Fi to Nexus.exe (port 9446).
 */
class PhoneAudioStreamService : Service() {

    companion object {
        const val ACTION_START = "com.example.audio.ACTION_START"
        const val ACTION_STOP = "com.example.audio.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_HOST_IP = "extra_host_ip"
        const val EXTRA_SESSION_KEY_HEX = "extra_session_key_hex"
        const val AUDIO_TCP_PORT = 9446

        private const val CHANNEL_ID = "nexus_audio_stream"
        private const val NOTIFICATION_ID = 9446

        private val _isStreaming = MutableStateFlow(false)
        val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

        private val _statusText = MutableStateFlow("")
        val statusText: StateFlow<String> = _statusText.asStateFlow()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var streamJob: Job? = null
    private var mediaProjection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopStreaming()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    _statusText.value = "Requires Android 10 or newer"
                    stopSelf()
                    return START_NOT_STICKY
                }
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val hostIp = intent.getStringExtra(EXTRA_HOST_IP).orEmpty()
                val sessionKeyHex = intent.getStringExtra(EXTRA_SESSION_KEY_HEX).orEmpty()

                if (resultCode != Activity.RESULT_OK || resultData == null || hostIp.isBlank() || sessionKeyHex.length != 64) {
                    _statusText.value = "Connect to your Windows PC first before streaming audio."
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundNotification(hostIp)
                startAudioCapture(resultCode, resultData, hostIp, sessionKeyHex)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotification(hostIp: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Nexus Audio Stream",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("Nexus Audio Stream Active")
            .setContentText("Streaming phone audio to $hostIp")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startAudioCapture(
        resultCode: Int,
        resultData: Intent,
        hostIp: String,
        sessionKeyHex: String
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            _statusText.value = "Audio permission required to capture playback."
            stopSelf()
            return
        }

        stopStreaming()

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpManager.getMediaProjection(resultCode, resultData)
        if (projection == null) {
            _statusText.value = "MediaProjection was denied or unavailable."
            stopSelf()
            return
        }
        mediaProjection = projection

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(48000)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        val minBuf = AudioRecord.getMinBufferSize(
            48000,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3840 * 2)

        val recorder = AudioRecord.Builder()
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(minBuf)
            .setAudioPlaybackCaptureConfig(captureConfig)
            .build()

        streamJob = serviceScope.launch {
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(hostIp, AUDIO_TCP_PORT), 4000)
                val out = socket.getOutputStream()

                // Send 32-byte authenticated session key header
                out.write(LanProtocol.hexToBytes(sessionKeyHex))
                out.flush()

                recorder.startRecording()
                _isStreaming.value = true
                _statusText.value = "Streaming phone audio → $hostIp"

                val buf = ByteArray(3840) // 20ms stereo 48kHz PCM
                while (isActive) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        out.write(buf, 0, read)
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                _statusText.value = "Audio stream stopped: ${e.message}"
            } finally {
                _isStreaming.value = false
                try {
                    recorder.stop()
                } catch (_: Exception) {
                }
                try {
                    recorder.release()
                } catch (_: Exception) {
                }
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                try {
                    mediaProjection?.stop()
                } catch (_: Exception) {
                }
                mediaProjection = null
                stopSelf()
            }
        }
    }

    private fun stopStreaming() {
        streamJob?.cancel()
        streamJob = null
        _isStreaming.value = false
        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
    }

    override fun onDestroy() {
        stopStreaming()
        serviceScope.cancel()
        super.onDestroy()
    }
}
