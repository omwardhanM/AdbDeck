package io.github.omwardhanm.adbdeck.state

import android.content.Context
import androidx.core.content.edit

class UiPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadThemeMode(): ThemeMode = ThemeMode.fromKey(prefs.getString(KEY_THEME, null))

    fun saveThemeMode(mode: ThemeMode) {
        prefs.edit { putString(KEY_THEME, mode.key) }
    }

    fun loadDynamicColor(): Boolean = prefs.getBoolean(KEY_DYNAMIC_COLOR, true)

    fun saveDynamicColor(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_DYNAMIC_COLOR, enabled) }
    }

    fun loadHapticsEnabled(): Boolean = prefs.getBoolean(KEY_HAPTICS, true)

    fun saveHapticsEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_HAPTICS, enabled) }
    }

    fun loadLastTab(): DeckTab = DeckTab.fromKey(prefs.getString(KEY_TAB, null))

    fun saveLastTab(tab: DeckTab) {
        prefs.edit { putString(KEY_TAB, tab.key) }
    }

    private companion object {
        const val PREFS_NAME = "adbdeck_ui_prefs"
        const val KEY_THEME = "theme_mode"
        const val KEY_DYNAMIC_COLOR = "dynamic_color"
        const val KEY_HAPTICS = "haptics_enabled"
        const val KEY_TAB = "last_tab"
    }
}
