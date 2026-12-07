package com.example.data

import android.content.Context
import android.content.SharedPreferences
import com.example.model.ThemeConfigState
import java.util.UUID

/**
 * Local-only persistence for paired Windows workstation trust record and Theme Color Studio.
 */
class LinkLocalPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("link_companion_prefs", Context.MODE_PRIVATE)

    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "android-" + UUID.randomUUID().toString().take(12)
        prefs.edit().putString("device_id", created).apply()
        return created
    }

    fun savePairedHost(record: PairedHostRecord) {
        prefs.edit()
            .putString("host_ip", record.host)
            .putInt("host_tcp", record.tcpPort)
            .putInt("host_udp", record.udpPort)
            .putString("host_fp", record.fingerprint)
            .putString("host_session_key", record.sessionKeyHex)
            .putString("host_device_id", record.deviceId)
            .putString("host_name", record.deviceName)
            .apply()
    }

    fun loadPairedHost(): PairedHostRecord? {
        val host = prefs.getString("host_ip", null) ?: return null
        val key = prefs.getString("host_session_key", null) ?: return null
        val fp = prefs.getString("host_fp", "") ?: ""
        return PairedHostRecord(
            host = host,
            tcpPort = prefs.getInt("host_tcp", 9443),
            udpPort = prefs.getInt("host_udp", 9444),
            fingerprint = fp,
            sessionKeyHex = key,
            deviceId = prefs.getString("host_device_id", getOrCreateDeviceId()) ?: getOrCreateDeviceId(),
            deviceName = prefs.getString("host_name", "WIN11-WORKSTATION") ?: "WIN11-WORKSTATION"
        )
    }

    fun clearPairedHost() {
        prefs.edit()
            .remove("host_ip")
            .remove("host_tcp")
            .remove("host_udp")
            .remove("host_fp")
            .remove("host_session_key")
            .remove("host_name")
            .apply()
    }

    fun saveThemeConfig(cfg: ThemeConfigState) {
        prefs.edit()
            .putString("theme_preset", cfg.selectedPresetId)
            .putBoolean("theme_custom", cfg.useCustomHues)
            .putFloat("theme_hue_primary", cfg.customPrimaryHue)
            .putFloat("theme_hue_secondary", cfg.customSecondaryHue)
            .putBoolean("theme_oled", cfg.deepOledDark)
            .apply()
    }

    fun loadThemeConfig(): ThemeConfigState {
        return ThemeConfigState(
            selectedPresetId = prefs.getString("theme_preset", "neon_sunset") ?: "neon_sunset",
            useCustomHues = prefs.getBoolean("theme_custom", false),
            customPrimaryHue = prefs.getFloat("theme_hue_primary", 325f),
            customSecondaryHue = prefs.getFloat("theme_hue_secondary", 38f),
            deepOledDark = prefs.getBoolean("theme_oled", false),
            isThemeStudioOpen = false
        )
    }
}
