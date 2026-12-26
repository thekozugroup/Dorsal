package dev.dorsal

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.dorsal.agent.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import androidx.core.content.edit

internal fun AgentSettings.containsKeyIn(text: String) = key.isNotBlank() && text.contains(key.trim())

/** One provider at a time. Keep the original store and key alias across upgrades. */
internal class Preferences(context: Context, private val secret: () -> SecretKey = ::providerSecret) {
    private val store = context.getSharedPreferences("dorsal_v1", Context.MODE_PRIVATE)

    fun pinned() = parsePin(store.getString("pin", null))
    fun pin(checks: List<Task>) = store.edit { putString("pin", checks.joinToString(",") { it.name }) }

    fun load(): AgentSettings {
        val provider = Provider.valueOf(store.getString("provider", Provider.OFFLINE.name)!!)
        if (provider == Provider.OFFLINE) return AgentSettings()
        val endpoint = if (provider == Provider.CUSTOM)
            requireNotNull(store.getString("endpoint", null)?.takeIf { it.isNotBlank() })
        else ""
        val certificate = if (provider == Provider.CUSTOM) store.getString("certificate", null)?.let {
            ServerCertificate(endpoint, it).also { pin -> require(pin.matches(endpoint.toHttpUrl())) }
        } else null
        val settings = AgentSettings(provider, store.getString("model", "")!!, endpoint = endpoint, certificate = certificate)
        val encoded = store.getString("secret", null)
        if (provider == Provider.CUSTOM && encoded == null) return settings
        val bytes = Base64.decode(requireNotNull(encoded), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(associatedData(provider, endpoint, certificate))
        val key = cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        return settings.copy(key = key)
    }

    @android.annotation.SuppressLint("UseKtx") // Need commit's return value to show persistence errors.
    fun save(config: AgentSettings) {
        val editor = store.edit().putString("provider", config.provider.name)
        editor.remove("secret").remove("model").remove("endpoint").remove("certificate")
        require(config.certificate == null || config.provider == Provider.CUSTOM)
        if (config.provider != Provider.OFFLINE) {
            val custom = config.provider == Provider.CUSTOM
            val endpoint = if (custom) config.endpoint.trim() else ""
            if (custom) {
                require(endpoint.isNotEmpty())
                editor.putString("endpoint", endpoint)
                config.certificate?.let {
                    require(it.matches(endpoint.toHttpUrl()))
                    editor.putString("certificate", it.sha256)
                }
            }
            require(!config.containsKeyIn(endpoint) && !config.containsKeyIn(config.model))
            editor.putString("model", config.model)
            if (config.key.isBlank()) {
                require(custom)
            } else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secret())
                cipher.updateAAD(associatedData(config.provider, endpoint, config.certificate))
                val ciphertext = cipher.iv + cipher.doFinal(config.key.encodeToByteArray())
                editor.putString("secret", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            }
        }
        check(editor.commit())
    }

    // Preserve 0.3.0 AAD for fixed providers. Custom keys belong to exactly one endpoint.
    private fun associatedData(provider: Provider, endpoint: String, certificate: ServerCertificate?) =
        (if (provider == Provider.CUSTOM) provider.name + "\u0000" + endpoint +
            (certificate?.let { "\u0000" + it.sha256 } ?: "") else provider.name).encodeToByteArray()
}

private fun providerSecret(): SecretKey {
    val alias = "dev.dorsal.provider.v1"
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
    }.generateKey()
}

internal fun parsePin(value: String?) = value.orEmpty().split(",").mapNotNull { name ->
    Task.checks.find { it.name == name }
}.distinct().take(Task.checks.size)
