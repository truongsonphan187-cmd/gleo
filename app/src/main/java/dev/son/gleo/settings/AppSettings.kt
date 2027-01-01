// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.settings

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class ThemeMode { SYSTEM, DARK, LIGHT }
enum class AppLanguage { SYSTEM, VI, EN }
enum class AudioEnhancerMode { DEFAULT, HFR_X }

data class SettingsState(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val reportHistory: Boolean = true,
    val preferAudioOverMv: Boolean = true,
    val sponsorBlockEnabled: Boolean = true,
    val volumeNormalization: Boolean = true,
    val autoPauseInactive: Boolean = true,
    val audioEnhancer: AudioEnhancerMode = AudioEnhancerMode.DEFAULT,
    val crossfadeSeconds: Int = 0,
    val cacheLimitMb: Int = 500,
    val wifiOnlyDownloads: Boolean = false,
    val onboardingSeen: Boolean = false,
) {
    fun effectiveLocale(): Pair<String, String> = when (language) {
        AppLanguage.VI -> "vi" to "VN"
        AppLanguage.EN -> "en" to "US"
        AppLanguage.SYSTEM -> {
            val sys = Locale.getDefault()
            val hl = if (sys.language.equals("vi", ignoreCase = true)) "vi" else "en"
            val gl = sys.country.takeIf { it.length == 2 }?.uppercase(Locale.ROOT)
                ?: if (hl == "vi") "VN" else "US"
            hl to gl
        }
    }
}

class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("gleo_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    val current: SettingsState get() = _state.value

    private fun load(): SettingsState = SettingsState(
        themeMode = runCatching { ThemeMode.valueOf(prefs.getString("themeMode", ThemeMode.SYSTEM.name)!!) }
            .getOrDefault(ThemeMode.SYSTEM),
        language = runCatching { AppLanguage.valueOf(prefs.getString("language", AppLanguage.SYSTEM.name)!!) }
            .getOrDefault(AppLanguage.SYSTEM),
        reportHistory = prefs.getBoolean("reportHistory", true),
        preferAudioOverMv = prefs.getBoolean("preferAudioOverMv", true),
        sponsorBlockEnabled = prefs.getBoolean("sponsorBlockEnabled", true),
        volumeNormalization = prefs.getBoolean("volumeNormalization", true),
        autoPauseInactive = prefs.getBoolean("autoPauseInactive", true),
        audioEnhancer = when (val raw = prefs.getString("audioEnhancer", AudioEnhancerMode.DEFAULT.name)) {
            "HFR_X", "AURA", "AIR_RESTORE" -> AudioEnhancerMode.HFR_X
            else -> runCatching { AudioEnhancerMode.valueOf(raw ?: AudioEnhancerMode.DEFAULT.name) }
                .getOrDefault(AudioEnhancerMode.DEFAULT)
        },
        crossfadeSeconds = prefs.getInt("crossfadeSeconds", 0).coerceIn(0, 12),
        cacheLimitMb = prefs.getInt("cacheLimitMb", 500).coerceIn(0, 4096),
        wifiOnlyDownloads = prefs.getBoolean("wifiOnlyDownloads", false),
        onboardingSeen = prefs.getBoolean("onboardingSeen", false),
    )

    fun update(transform: (SettingsState) -> SettingsState) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit {
            putString("themeMode", next.themeMode.name)
            putString("language", next.language.name)
            putBoolean("reportHistory", next.reportHistory)
            putBoolean("preferAudioOverMv", next.preferAudioOverMv)
            putBoolean("sponsorBlockEnabled", next.sponsorBlockEnabled)
            putBoolean("volumeNormalization", next.volumeNormalization)
            putBoolean("autoPauseInactive", next.autoPauseInactive)
            putString("audioEnhancer", next.audioEnhancer.name)
            putInt("crossfadeSeconds", next.crossfadeSeconds)
            putInt("cacheLimitMb", next.cacheLimitMb)
            putBoolean("wifiOnlyDownloads", next.wifiOnlyDownloads)
            putBoolean("onboardingSeen", next.onboardingSeen)
        }
    }
}
