package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.data.LanTransportClient
import com.example.data.LinkLocalPrefs
import com.example.model.LinkScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Android Home Screen Quick Controls Widget for Link:
 * - Direct LAN RPCs: Media Play/Pause, Next, Previous, Mute, Push Phone Clipboard, Ping
 * - 1-Tap Deep-Links: XL Trackpad, Presentation & Laser, File Transfer
 */
class LinkQuickWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val ACTION_PING = "com.example.widget.ACTION_PING"
        private const val ACTION_MEDIA_PLAY_PAUSE = "com.example.widget.ACTION_MEDIA_PLAY_PAUSE"
        private const val ACTION_MEDIA_NEXT = "com.example.widget.ACTION_MEDIA_NEXT"
        private const val ACTION_MEDIA_PREV = "com.example.widget.ACTION_MEDIA_PREV"
        private const val ACTION_MEDIA_MUTE = "com.example.widget.ACTION_MEDIA_MUTE"
        private const val ACTION_PUSH_CLIPBOARD = "com.example.widget.ACTION_PUSH_CLIPBOARD"
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val host = LinkLocalPrefs(context).loadPairedHost()
        val title = if (host != null) "● ${host.deviceName}" else "○ NEXUS • Not Paired"
        val status = if (host != null) host.host else "Open app to scan QR"
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildViews(context, title, status))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action !in setOf(
                ACTION_PING,
                ACTION_MEDIA_PLAY_PAUSE,
                ACTION_MEDIA_NEXT,
                ACTION_MEDIA_PREV,
                ACTION_MEDIA_MUTE,
                ACTION_PUSH_CLIPBOARD
            )
        ) {
            return
        }

        val pendingResult = goAsync()
        val clipboardText = if (action == ACTION_PUSH_CLIPBOARD) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        } else {
            ""
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val host = LinkLocalPrefs(context).loadPairedHost()
                if (host == null) {
                    updateAllWidgets(context, "○ LINK • Not Paired", "Scan QR first")
                    return@launch
                }

                val client = LanTransportClient()
                val resume = client.resumeSession(host)
                if (resume.isFailure) {
                    updateAllWidgets(context, "○ ${host.deviceName}", "PC Offline")
                    return@launch
                }

                val feedback = try {
                    when (action) {
                        ACTION_PING -> {
                            val batt = resume.getOrNull()?.optInt("laptopBatteryPercent", 100) ?: 100
                            "Online • $batt%"
                        }
                        ACTION_MEDIA_PLAY_PAUSE -> {
                            client.sendRpc("media.command", JSONObject().put("action", "play_pause"))
                            "Toggled Play/Pause"
                        }
                        ACTION_MEDIA_NEXT -> {
                            client.sendRpc("media.command", JSONObject().put("action", "next"))
                            "Next Track"
                        }
                        ACTION_MEDIA_PREV -> {
                            client.sendRpc("media.command", JSONObject().put("action", "previous"))
                            "Previous Track"
                        }
                        ACTION_MEDIA_MUTE -> {
                            client.sendRpc("media.command", JSONObject().put("action", "mute"))
                            "Toggled Mute"
                        }
                        ACTION_PUSH_CLIPBOARD -> {
                            if (clipboardText.isEmpty()) {
                                "Clipboard empty"
                            } else {
                                client.sendRpc("clipboard.push", JSONObject().put("text", clipboardText))
                                "Pushed ${clipboardText.length} chars"
                            }
                        }
                        else -> "OK"
                    }
                } finally {
                    client.disconnect()
                }

                updateAllWidgets(context, "● ${host.deviceName}", feedback)
            } catch (_: Exception) {
                updateAllWidgets(context, "○ LINK", "Connection error")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun updateAllWidgets(context: Context, title: String, status: String) {
        val mgr = AppWidgetManager.getInstance(context)
        val ids = mgr.getAppWidgetIds(ComponentName(context, LinkQuickWidgetProvider::class.java))
        val views = buildViews(context, title, status)
        for (id in ids) {
            mgr.updateAppWidget(id, views)
        }
    }

    private fun buildViews(context: Context, title: String, status: String): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_link_quick)
        views.setTextViewText(R.id.widget_device_title, title)
        views.setTextViewText(R.id.widget_status_text, status)

        // Direct LAN RPC buttons
        views.setOnClickPendingIntent(R.id.widget_btn_ping, broadcastIntent(context, ACTION_PING, 101))
        views.setOnClickPendingIntent(R.id.widget_btn_prev, broadcastIntent(context, ACTION_MEDIA_PREV, 102))
        views.setOnClickPendingIntent(R.id.widget_btn_play_pause, broadcastIntent(context, ACTION_MEDIA_PLAY_PAUSE, 103))
        views.setOnClickPendingIntent(R.id.widget_btn_next, broadcastIntent(context, ACTION_MEDIA_NEXT, 104))
        views.setOnClickPendingIntent(R.id.widget_btn_mute, broadcastIntent(context, ACTION_MEDIA_MUTE, 105))
        views.setOnClickPendingIntent(R.id.widget_btn_push_clip, broadcastIntent(context, ACTION_PUSH_CLIPBOARD, 106))

        // Deep-link Activity launch buttons
        views.setOnClickPendingIntent(R.id.widget_device_title, screenIntent(context, LinkScreen.HOME, 200))
        views.setOnClickPendingIntent(R.id.widget_btn_trackpad, screenIntent(context, LinkScreen.REMOTE, 201))
        views.setOnClickPendingIntent(R.id.widget_btn_slides, screenIntent(context, LinkScreen.PRESENTATION, 202))
        views.setOnClickPendingIntent(R.id.widget_btn_files, screenIntent(context, LinkScreen.FILES, 203))

        return views
    }

    private fun broadcastIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, LinkQuickWidgetProvider::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun screenIntent(context: Context, screen: LinkScreen, reqCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_START_SCREEN, screen.route)
        }
        return PendingIntent.getActivity(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
