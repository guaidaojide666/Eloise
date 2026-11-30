package com.eloise.app.core.provider

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface CredentialStore {
    suspend fun putSecret(alias: String, secret: String)
    suspend fun getSecret(alias: String): String?
    suspend fun deleteSecret(alias: String)
    suspend fun hasSecret(alias: String): Boolean
}

class InMemoryCredentialStore(
    initialSecrets: Map<String, String> = emptyMap()
) : CredentialStore {
    private val map = ConcurrentHashMap<String, String>(initialSecrets)

    override suspend fun putSecret(alias: String, secret: String) {
        val trimmed = secret.trim()
        require(trimmed.isNotEmpty()) { "Secret for '$alias' must not be blank" }
        map[alias] = trimmed
    }

    override suspend fun getSecret(alias: String): String? = map[alias]

    override suspend fun deleteSecret(alias: String) {
        map.remove(alias)
    }

    override suspend fun hasSecret(alias: String): Boolean = !map[alias].isNullOrBlank()
}

/**
 * Hardware-backed AEAD credential vault powered by Google Tink + Android Keystore.
 * Ciphertexts are stored in an isolated private SharedPreferences file; plaintext keys
 * never touch disk or backup archives.
 */
class TinkCredentialVault(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : CredentialStore {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val aead: Aead by lazy {
        AeadConfig.register()
        val keysetHandle = AndroidKeysetManager.Builder()
            .withSharedPref(appContext, KEYSET_PREFS_NAME, KEYSET_PREF_KEY)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
        keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    override suspend fun putSecret(alias: String, secret: String): Unit = withContext(ioDispatcher) {
        val clean = secret.trim()
        require(clean.isNotEmpty()) { "API key cannot be empty" }
        val aad = alias.toByteArray(StandardCharsets.UTF_8)
        val encrypted = aead.encrypt(clean.toByteArray(StandardCharsets.UTF_8), aad)
        val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        prefs.edit().putString(alias, encoded).apply()
    }

    override suspend fun getSecret(alias: String): String? = withContext(ioDispatcher) {
        val encoded = prefs.getString(alias, null) ?: return@withContext null
        runCatching {
            val cipherBytes = Base64.decode(encoded, Base64.NO_WRAP)
            val aad = alias.toByteArray(StandardCharsets.UTF_8)
            val plainBytes = aead.decrypt(cipherBytes, aad)
            String(plainBytes, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    override suspend fun deleteSecret(alias: String): Unit = withContext(ioDispatcher) {
        prefs.edit().remove(alias).apply()
    }

    override suspend fun hasSecret(alias: String): Boolean = getSecret(alias) != null

    companion object {
        private const val VAULT_PREFS_NAME = "eloise_credential_ciphertexts"
        private const val KEYSET_PREFS_NAME = "eloise_tink_keyset"
        private const val KEYSET_PREF_KEY = "master_aead_keyset"
        private const val MASTER_KEY_URI = "android-keystore://eloise_master_aead_key"
    }
}

object ApiKeyMasker {
    fun mask(rawKey: String?): String {
        val clean = rawKey?.trim().orEmpty()
        if (clean.isEmpty()) return "未配置"
        if (clean.length <= 8) return "****"
        return "${clean.take(5)}••••${clean.takeLast(4)}"
    }

    fun readKeyFromLocalFile(file: File): Result<String> = runCatching {
        require(file.exists() && file.isFile) { "密钥文件不存在: ${file.name}" }
        val key = file.readText(StandardCharsets.UTF_8).trim()
        require(key.length >= 12) { "密钥长度不合法" }
        key
    }
}
