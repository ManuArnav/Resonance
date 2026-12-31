package com.resonance.core.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.resonance.core.data.model.PreferredAudioFormat
import com.resonance.core.data.model.SoulseekMode
import com.resonance.core.data.model.ThemePreference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.resonanceDataStore: DataStore<Preferences> by preferencesDataStore(name = "resonance_prefs")

data class UserPreferences(
    val soulseekMode: SoulseekMode = SoulseekMode.SLSKD,
    val slskdBaseUrl: String = "http://192.168.1.100:5030",
    val slskdApiKey: String = "",
    val soulseekUsername: String = "",
    val soulseekPassword: String = "",
    val shareEnabled: Boolean = false,
    val shareFolderUri: String? = null,
    val downloadTreeUri: String? = null,
    val preferredFormat: PreferredAudioFormat = PreferredAudioFormat.FLAC,
    val autoEmbedTagsOnDownload: Boolean = true,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val useDynamicColor: Boolean = true,
    val contactEmail: String = "resonance-android@users.noreply.github.com",
)

@Singleton
class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val SOULSEEK_MODE = stringPreferencesKey("soulseek_mode")
        val SLSKD_URL = stringPreferencesKey("slskd_url")
        val SLSKD_API_KEY = stringPreferencesKey("slskd_api_key")
        val SLSK_USERNAME = stringPreferencesKey("slsk_username")
        val SLSK_PASSWORD = stringPreferencesKey("slsk_password")
        val SHARE_ENABLED = booleanPreferencesKey("share_enabled")
        val SHARE_FOLDER_URI = stringPreferencesKey("share_folder_uri")
        val DOWNLOAD_TREE_URI = stringPreferencesKey("download_tree_uri")
        val PREFERRED_FORMAT = stringPreferencesKey("preferred_format")
        val AUTO_EMBED_TAGS = booleanPreferencesKey("auto_embed_tags")
        val THEME_PREF = stringPreferencesKey("theme_pref")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val CONTACT_EMAIL = stringPreferencesKey("contact_email")
    }

    val preferences: Flow<UserPreferences> = context.resonanceDataStore.data.map { prefs ->
        UserPreferences(
            soulseekMode = prefs[Keys.SOULSEEK_MODE]?.let {
                runCatching { SoulseekMode.valueOf(it) }.getOrNull()
            } ?: SoulseekMode.SLSKD,
            slskdBaseUrl = prefs[Keys.SLSKD_URL] ?: "http://192.168.1.100:5030",
            slskdApiKey = prefs[Keys.SLSKD_API_KEY] ?: "",
            soulseekUsername = prefs[Keys.SLSK_USERNAME] ?: "",
            soulseekPassword = prefs[Keys.SLSK_PASSWORD] ?: "",
            shareEnabled = prefs[Keys.SHARE_ENABLED] ?: false,
            shareFolderUri = prefs[Keys.SHARE_FOLDER_URI],
            downloadTreeUri = prefs[Keys.DOWNLOAD_TREE_URI],
            preferredFormat = prefs[Keys.PREFERRED_FORMAT]?.let {
                runCatching { PreferredAudioFormat.valueOf(it) }.getOrNull()
            } ?: PreferredAudioFormat.FLAC,
            autoEmbedTagsOnDownload = prefs[Keys.AUTO_EMBED_TAGS] ?: true,
            themePreference = prefs[Keys.THEME_PREF]?.let {
                runCatching { ThemePreference.valueOf(it) }.getOrNull()
            } ?: ThemePreference.SYSTEM,
            useDynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
            contactEmail = prefs[Keys.CONTACT_EMAIL] ?: "resonance-android@users.noreply.github.com",
        )
    }

    suspend fun update(transform: (UserPreferences) -> UserPreferences) {
        context.resonanceDataStore.edit { mutable ->
            val current = UserPreferences(
                soulseekMode = mutable[Keys.SOULSEEK_MODE]?.let {
                    runCatching { SoulseekMode.valueOf(it) }.getOrNull()
                } ?: SoulseekMode.SLSKD,
                slskdBaseUrl = mutable[Keys.SLSKD_URL] ?: "http://192.168.1.100:5030",
                slskdApiKey = mutable[Keys.SLSKD_API_KEY] ?: "",
                soulseekUsername = mutable[Keys.SLSK_USERNAME] ?: "",
                soulseekPassword = mutable[Keys.SLSK_PASSWORD] ?: "",
                shareEnabled = mutable[Keys.SHARE_ENABLED] ?: false,
                shareFolderUri = mutable[Keys.SHARE_FOLDER_URI],
                downloadTreeUri = mutable[Keys.DOWNLOAD_TREE_URI],
                preferredFormat = mutable[Keys.PREFERRED_FORMAT]?.let {
                    runCatching { PreferredAudioFormat.valueOf(it) }.getOrNull()
                } ?: PreferredAudioFormat.FLAC,
                autoEmbedTagsOnDownload = mutable[Keys.AUTO_EMBED_TAGS] ?: true,
                themePreference = mutable[Keys.THEME_PREF]?.let {
                    runCatching { ThemePreference.valueOf(it) }.getOrNull()
                } ?: ThemePreference.SYSTEM,
                useDynamicColor = mutable[Keys.DYNAMIC_COLOR] ?: true,
                contactEmail = mutable[Keys.CONTACT_EMAIL] ?: "resonance-android@users.noreply.github.com",
            )
            val updated = transform(current)
            mutable[Keys.SOULSEEK_MODE] = updated.soulseekMode.name
            mutable[Keys.SLSKD_URL] = updated.slskdBaseUrl
            mutable[Keys.SLSKD_API_KEY] = updated.slskdApiKey
            mutable[Keys.SLSK_USERNAME] = updated.soulseekUsername
            mutable[Keys.SLSK_PASSWORD] = updated.soulseekPassword
            mutable[Keys.SHARE_ENABLED] = updated.shareEnabled
            if (updated.shareFolderUri != null) mutable[Keys.SHARE_FOLDER_URI] = updated.shareFolderUri
            else mutable.remove(Keys.SHARE_FOLDER_URI)
            if (updated.downloadTreeUri != null) mutable[Keys.DOWNLOAD_TREE_URI] = updated.downloadTreeUri
            else mutable.remove(Keys.DOWNLOAD_TREE_URI)
            mutable[Keys.PREFERRED_FORMAT] = updated.preferredFormat.name
            mutable[Keys.AUTO_EMBED_TAGS] = updated.autoEmbedTagsOnDownload
            mutable[Keys.THEME_PREF] = updated.themePreference.name
            mutable[Keys.DYNAMIC_COLOR] = updated.useDynamicColor
            mutable[Keys.CONTACT_EMAIL] = updated.contactEmail
        }
    }
}
