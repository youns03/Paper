package com.example.core.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.AppLanguage
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TemplateId
import com.example.domain.model.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "waraq_prefs")

data class UserPrefs(
    val language: AppLanguage = AppLanguage.AR,
    val theme: ThemePreference = ThemePreference.LIGHT,
    val defaultMode: ReconstructionMode = ReconstructionMode.HYBRID_MODERN,
    val defaultTemplate: TemplateId = TemplateId.MODERN_PRO
)

class UserPreferencesRepository(private val context: Context) {
    private object Keys {
        val LANGUAGE = stringPreferencesKey("app_language")
        val THEME = stringPreferencesKey("theme_mode")
        val DEFAULT_MODE = stringPreferencesKey("default_reconstruction_mode")
        val DEFAULT_TEMPLATE = stringPreferencesKey("default_template")
    }

    val prefsFlow: Flow<UserPrefs> = context.dataStore.data.map { p ->
        UserPrefs(
            language = p[Keys.LANGUAGE]?.let { runCatching { AppLanguage.valueOf(it) }.getOrNull() }
                ?: AppLanguage.AR,
            theme = p[Keys.THEME]?.let { runCatching { ThemePreference.valueOf(it) }.getOrNull() }
                ?: ThemePreference.LIGHT,
            defaultMode = p[Keys.DEFAULT_MODE]?.let {
                runCatching { ReconstructionMode.valueOf(it) }.getOrNull()
            } ?: ReconstructionMode.HYBRID_MODERN,
            defaultTemplate = p[Keys.DEFAULT_TEMPLATE]?.let {
                runCatching { TemplateId.valueOf(it) }.getOrNull()
            } ?: TemplateId.MODERN_PRO
        )
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.dataStore.edit { it[Keys.LANGUAGE] = language.name }
    }

    suspend fun setTheme(theme: ThemePreference) {
        context.dataStore.edit { it[Keys.THEME] = theme.name }
    }

    suspend fun setDefaultMode(mode: ReconstructionMode) {
        context.dataStore.edit { it[Keys.DEFAULT_MODE] = mode.name }
    }

    suspend fun setDefaultTemplate(templateId: TemplateId) {
        context.dataStore.edit { it[Keys.DEFAULT_TEMPLATE] = templateId.name }
    }
}
