package com.example.core.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.AppLanguage
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TemplateId
import com.example.domain.model.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.net.URI

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "waraq_prefs")

/**
 * No backend is bundled with the Android APK. Require an explicit reachable
 * URL instead of silently using 10.0.2.2, which works only in the emulator.
 */
const val DEFAULT_BACKEND_BASE_URL: String = ""

/** Hosts for which plain HTTP is acceptable (local development only). */
private val LOCAL_DEV_HOSTS: Set<String> = setOf(
    "127.0.0.1",
    "localhost",
    "10.0.2.2",
    "10.0.3.2"
)

/**
 * Validates and normalizes a user-supplied backend base URL.
 *
 * Rules:
 * - Must be an absolute http/https URL with a host.
 * - Must end with `/` after normalization (Retrofit requires this).
 * - Release builds require HTTPS for every host.
 * - Debug builds may use HTTP only for localhost/emulator/private-LAN hosts
 *   (192.168.x.x, 10.x.x.x, 172.16-31.x.x) during trusted local development.
 *
 * @return the normalized URL with a trailing slash, or null if invalid.
 */
fun normalizeBackendBaseUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase() ?: return null
    if (uri.userInfo != null) return null
    val isLocal = host in LOCAL_DEV_HOSTS || isPrivateLanHost(host)
    // Cleartext is a debug-only convenience for the emulator/private LAN.
    // Release builds must use HTTPS even for private IP addresses.
    if (scheme == "http" && !(com.example.BuildConfig.DEBUG && isLocal)) return null
    val base = trimmed.trimEnd('/')
    return "$base/"
}

private fun isPrivateLanHost(host: String): Boolean {
    val parts = host.split(".")
    if (parts.size != 4) return false
    val octets = parts.mapNotNull { it.toIntOrNull() }
    if (octets.size != 4 || octets.any { it !in 0..255 }) return false
    val (a, b) = octets[0] to octets[1]
    return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
}

/** True when [url] is usable for backend calls (passes [normalizeBackendBaseUrl]). */
fun isUsableBackendBaseUrl(url: String): Boolean = normalizeBackendBaseUrl(url) != null

/**
 * Feature flag controlling Stage 4 OCR routing.
 * Keeping [GEMINI_FREE_TIER] intact behind this flag ensures zero disruption
 * until the self-hosted backend passes Arabic benchmark acceptance gates.
 */
enum class OcrProviderMode {
    GEMINI_FREE_TIER,
    SELF_HOSTED_BACKEND
}

data class UserPrefs(
    val language: AppLanguage = AppLanguage.AR,
    val theme: ThemePreference = ThemePreference.LIGHT,
    val defaultMode: ReconstructionMode = ReconstructionMode.HYBRID_MODERN,
    val defaultTemplate: TemplateId = TemplateId.MODERN_PRO,
    /** Normalized backend base URL (always ends with `/`); see [normalizeBackendBaseUrl]. */
    val backendBaseUrl: String = DEFAULT_BACKEND_BASE_URL,
    /** Decrypted in memory only; encrypted with Android Keystore at rest. */
    val backendApiToken: String = "",
    /** Gemini key decrypted only in app memory; encrypted at rest using Android Keystore. */
    val geminiApiKey: String = "",
    /** User-selectable Gemini model ID used for OCR and rewrite calls. */
    val geminiModel: String = com.example.data.ai.GeminiDocumentAiRepository.DEFAULT_MODEL,
    /** Official Google AI Studio Free Tier pacing mode (no billing): spaces out OCR batches to protect RPM/RPD. */
    val geminiFreeTierMode: Boolean = true,
    /** Feature flag selecting between self-hosted Paper backend and Gemini Free Tier. */
    val ocrProviderMode: OcrProviderMode = OcrProviderMode.GEMINI_FREE_TIER
)

class UserPreferencesRepository(private val context: Context) {
    private object Keys {
        val LANGUAGE = stringPreferencesKey("app_language")
        val THEME = stringPreferencesKey("theme_mode")
        val DEFAULT_MODE = stringPreferencesKey("default_reconstruction_mode")
        val DEFAULT_TEMPLATE = stringPreferencesKey("default_template")
        val BACKEND_BASE_URL = stringPreferencesKey("backend_base_url")
        val BACKEND_API_TOKEN = stringPreferencesKey("backend_api_token_encrypted")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key_encrypted")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model_id")
        val GEMINI_FREE_TIER_MODE = booleanPreferencesKey("gemini_free_tier_mode")
        val OCR_PROVIDER_MODE = stringPreferencesKey("ocr_provider_mode")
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
            } ?: TemplateId.MODERN_PRO,
            backendBaseUrl = p[Keys.BACKEND_BASE_URL]
                ?.let { normalizeBackendBaseUrl(it) }
                ?: DEFAULT_BACKEND_BASE_URL,
            backendApiToken = BackendTokenCipher.decrypt(p[Keys.BACKEND_API_TOKEN]),
            geminiApiKey = BackendTokenCipher.decrypt(p[Keys.GEMINI_API_KEY]),
            geminiModel = p[Keys.GEMINI_MODEL]?.trim()?.ifBlank { null }
                ?: com.example.data.ai.GeminiDocumentAiRepository.DEFAULT_MODEL,
            geminiFreeTierMode = p[Keys.GEMINI_FREE_TIER_MODE] ?: true,
            ocrProviderMode = p[Keys.OCR_PROVIDER_MODE]?.let {
                runCatching { OcrProviderMode.valueOf(it) }.getOrNull()
            } ?: OcrProviderMode.GEMINI_FREE_TIER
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

    /**
     * Persists a validated backend base URL.
     * @return true when the URL was accepted and stored.
     */
    suspend fun setBackendBaseUrl(rawUrl: String): Boolean {
        val normalized = normalizeBackendBaseUrl(rawUrl) ?: return false
        context.dataStore.edit { it[Keys.BACKEND_BASE_URL] = normalized }
        return true
    }

    /** Stores the bearer token encrypted by a non-exportable Android Keystore key. */
    suspend fun setBackendApiToken(rawToken: String): Boolean {
        return runCatching {
            context.dataStore.edit { prefs ->
                if (rawToken.isBlank()) {
                    prefs.remove(Keys.BACKEND_API_TOKEN)
                } else {
                    prefs[Keys.BACKEND_API_TOKEN] = BackendTokenCipher.encrypt(rawToken.trim())
                }
            }
        }.isSuccess
    }

    /** Stores or clears the user's Gemini Developer API key encrypted at rest. */
    suspend fun setGeminiApiKey(rawKey: String): Boolean {
        return runCatching {
            context.dataStore.edit { preferences ->
                if (rawKey.isBlank()) preferences.remove(Keys.GEMINI_API_KEY)
                else preferences[Keys.GEMINI_API_KEY] = BackendTokenCipher.encrypt(rawKey.trim())
            }
        }.isSuccess
    }

    /** Stores the selected Gemini model ID (resets to default when blank). */
    suspend fun setGeminiModel(rawModel: String) {
        val cleaned = rawModel.trim().removePrefix("models/")
            .ifBlank { com.example.data.ai.GeminiDocumentAiRepository.DEFAULT_MODEL }
        context.dataStore.edit { preferences ->
            preferences[Keys.GEMINI_MODEL] = cleaned
        }
    }

    /** Enables or disables Google AI Studio Free Tier request pacing (enabled by default). */
    suspend fun setGeminiFreeTierMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[Keys.GEMINI_FREE_TIER_MODE] = enabled
        }
    }

    /** Switches Stage 4 OCR between the self-hosted backend and Gemini Free Tier. */
    suspend fun setOcrProviderMode(mode: OcrProviderMode) {
        context.dataStore.edit { preferences ->
            preferences[Keys.OCR_PROVIDER_MODE] = mode.name
        }
    }
}
