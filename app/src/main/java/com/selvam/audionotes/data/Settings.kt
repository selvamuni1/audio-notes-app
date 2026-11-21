package com.selvam.audionotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val modelId: String = "small",
    /** fewer threads = cooler phone, more threads = faster */
    val threads: Int = 4,
    /** true = always give English text (whisper translate) */
    val toEnglish: Boolean = true,
    /** "auto" or a whisper language code */
    val language: String = "auto",
    val autoStartOnShare: Boolean = true,
    val autoNotes: Boolean = true,
)

object Settings {
    private const val PREFS = "settings"
    private val _state = MutableStateFlow(AppSettings())
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        val p = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = AppSettings()
        _state.value = AppSettings(
            modelId = p.getString("modelId", d.modelId) ?: d.modelId,
            threads = p.getInt("threads", d.threads),
            toEnglish = p.getBoolean("toEnglish", d.toEnglish),
            language = p.getString("language", d.language) ?: d.language,
            autoStartOnShare = p.getBoolean("autoStartOnShare", d.autoStartOnShare),
            autoNotes = p.getBoolean("autoNotes", d.autoNotes),
        )
    }

    val current: AppSettings get() = _state.value

    fun update(block: (AppSettings) -> AppSettings) {
        val s = block(_state.value)
        _state.value = s
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("modelId", s.modelId)
            .putInt("threads", s.threads)
            .putBoolean("toEnglish", s.toEnglish)
            .putString("language", s.language)
            .putBoolean("autoStartOnShare", s.autoStartOnShare)
            .putBoolean("autoNotes", s.autoNotes)
            .apply()
    }
}
