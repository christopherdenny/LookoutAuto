package org.applebush.lookout.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore("lookout")

/** Persists connection settings. Secrets (JWT, CF Access secret) are encrypted with a Keystore key. */
class SettingsStore(private val ctx: Context) {

    data class Saved(
        val baseUrl: String? = null,
        val mode: String? = null, // "auth" | "open"
        val token: String? = null,
        val cfClientId: String? = null,
        val cfClientSecret: String? = null,
        val certPin: String? = null,
        val lastSeen: Double = 0.0,
    )

    private object K {
        val URL = stringPreferencesKey("base_url")
        val MODE = stringPreferencesKey("mode")
        val TOKEN = stringPreferencesKey("token_enc")
        val CF_ID = stringPreferencesKey("cf_id")
        val CF_SECRET = stringPreferencesKey("cf_secret_enc")
        val PIN = stringPreferencesKey("cert_pin")
        val LAST_SEEN = doublePreferencesKey("last_seen")
    }

    suspend fun load(): Saved = ctx.dataStore.data.first().let { p ->
        Saved(
            baseUrl = p[K.URL],
            mode = p[K.MODE],
            token = p[K.TOKEN]?.let(SecretBox::decrypt),
            cfClientId = p[K.CF_ID],
            cfClientSecret = p[K.CF_SECRET]?.let(SecretBox::decrypt),
            certPin = p[K.PIN],
            lastSeen = p[K.LAST_SEEN] ?: 0.0,
        )
    }

    suspend fun saveConnection(url: String, mode: String, token: String?, cfId: String?, cfSecret: String?, pin: String?) {
        ctx.dataStore.edit { p ->
            p[K.URL] = url
            p[K.MODE] = mode
            p.putOrRemove(K.TOKEN, token?.let(SecretBox::encrypt))
            p.putOrRemove(K.CF_ID, cfId?.ifBlank { null })
            p.putOrRemove(K.CF_SECRET, cfSecret?.ifBlank { null }?.let(SecretBox::encrypt))
            p.putOrRemove(K.PIN, pin?.ifBlank { null })
        }
    }

    suspend fun saveToken(token: String) = ctx.dataStore.edit { it[K.TOKEN] = SecretBox.encrypt(token) }

    suspend fun getString(name: String): String? = ctx.dataStore.data.first()[stringPreferencesKey(name)]
    suspend fun putString(name: String, value: String) = ctx.dataStore.edit { it[stringPreferencesKey(name)] = value }
    suspend fun getDouble(name: String): Double? = ctx.dataStore.data.first()[doublePreferencesKey(name)]
    suspend fun putDouble(name: String, value: Double) = ctx.dataStore.edit { it[doublePreferencesKey(name)] = value }

    suspend fun getSecret(name: String): String? = getString(name)?.let(SecretBox::decrypt)
    suspend fun putSecret(name: String, value: String?) = ctx.dataStore.edit {
        if (value.isNullOrEmpty()) it.remove(stringPreferencesKey(name))
        else it[stringPreferencesKey(name)] = SecretBox.encrypt(value)
    }

    suspend fun setLastSeen(ts: Double) = ctx.dataStore.edit { it[K.LAST_SEEN] = ts }

    /** Sign out: forget the token and mode, keep URL / pin / CF id for convenience. */
    suspend fun clearAuth() = ctx.dataStore.edit {
        it.remove(K.TOKEN)
        it.remove(K.MODE)
    }

    private fun <T> androidx.datastore.preferences.core.MutablePreferences.putOrRemove(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else this[key] = value
    }
}

private object SecretBox {
    private const val ALIAS = "lookout_secrets"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String? = runCatching {
        val all = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        String(c.doFinal(all, 12, all.size - 12))
    }.getOrNull()
}
