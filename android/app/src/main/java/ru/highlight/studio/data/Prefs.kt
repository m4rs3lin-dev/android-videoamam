package ru.highlight.studio.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import ru.highlight.studio.BuildConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM ключом из Android Keystore. Токены не хранятся в открытом виде. */
object SecureStore {
    private const val ALIAS = "highlight_tokens"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
        )
        return gen.generateKey()
    }

    fun encrypt(text: String): String {
        if (text.isEmpty()) return ""
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(data: String): String {
        if (data.isEmpty()) return ""
        return runCatching {
            val bytes = Base64.decode(data, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            String(c.doFinal(bytes, 12, bytes.size - 12))
        }.getOrDefault("")
    }
}

private val Context.store by preferencesDataStore("settings")

data class AppSettings(
    val twitchClientId: String = "",
    val serverUrl: String = "",
    val serverToken: String = "",
    val language: String = "ru",
    val defaultClipJson: String = "",
    val onboarded: Boolean = false,
)

data class TwitchTokens(val access: String, val refresh: String, val scopes: String, val userId: String, val login: String)

class Prefs(private val context: Context) {
    private object K {
        val clientId = stringPreferencesKey("twitch_client_id")
        val access = stringPreferencesKey("twitch_access_enc")
        val refresh = stringPreferencesKey("twitch_refresh_enc")
        val scopes = stringPreferencesKey("twitch_scopes")
        val userId = stringPreferencesKey("twitch_user_id")
        val login = stringPreferencesKey("twitch_login")
        val serverUrl = stringPreferencesKey("server_url")
        val serverToken = stringPreferencesKey("server_token_enc")
        val language = stringPreferencesKey("language")
        val defaultClip = stringPreferencesKey("default_clip")
        val onboarded = booleanPreferencesKey("onboarded")
    }

    val settings: Flow<AppSettings> = context.store.data.map {
        AppSettings(
            twitchClientId = it[K.clientId]?.takeIf { s -> s.isNotBlank() } ?: BuildConfig.TWITCH_CLIENT_ID,
            serverUrl = it[K.serverUrl].orEmpty(),
            serverToken = SecureStore.decrypt(it[K.serverToken].orEmpty()),
            language = it[K.language] ?: "ru",
            defaultClipJson = it[K.defaultClip].orEmpty(),
            onboarded = it[K.onboarded] ?: false,
        )
    }

    val tokens: Flow<TwitchTokens?> = context.store.data.map {
        val access = SecureStore.decrypt(it[K.access].orEmpty())
        if (access.isEmpty()) null else TwitchTokens(
            access, SecureStore.decrypt(it[K.refresh].orEmpty()), it[K.scopes].orEmpty(), it[K.userId].orEmpty(), it[K.login].orEmpty()
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setClientId(v: String) = context.store.edit { it[K.clientId] = v.trim() }
    suspend fun setServer(url: String, token: String) = context.store.edit {
        it[K.serverUrl] = url.trim()
        it[K.serverToken] = SecureStore.encrypt(token.trim())
    }
    suspend fun setLanguage(v: String) = context.store.edit { it[K.language] = v }
    suspend fun setDefaultClip(json: String) = context.store.edit { it[K.defaultClip] = json }
    suspend fun setOnboarded() = context.store.edit { it[K.onboarded] = true }

    suspend fun saveTokens(t: TwitchTokens) = context.store.edit {
        it[K.access] = SecureStore.encrypt(t.access)
        it[K.refresh] = SecureStore.encrypt(t.refresh)
        it[K.scopes] = t.scopes
        it[K.userId] = t.userId
        it[K.login] = t.login
    }

    suspend fun clearTokens() = context.store.edit {
        listOf(K.access, K.refresh, K.scopes, K.userId, K.login).forEach { k -> it.remove(k) }
    }
}
