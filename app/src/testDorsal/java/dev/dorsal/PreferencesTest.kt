package dev.dorsal

import android.app.Application
import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.Provider
import dev.dorsal.agent.ServerCertificate
import dev.dorsal.agent.Task
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

/** Exercise the production preference format with a test-only JCA key in place of Android Keystore. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreferencesTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val raw get() = app.getSharedPreferences("dorsal_v1", Context.MODE_PRIVATE)
    private val fixtureKey by lazy { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
    private fun open() = Preferences(app) { fixtureKey }
    private val custom = AgentSettings(Provider.CUSTOM, "my-model",
        endpoint = "https://provider.example/v1/chat/completions")

    @Before @After fun reset() {
        raw.edit(commit = true) { clear() }
    }

    @Test fun oldOfflinePreferencesAndPinsSurviveCustomNoAuthThenSwitchBack() {
        raw.edit(commit = true) {
            putString("pin", "BATTERY,CLOCK")
            putString("provider", "OFFLINE")
        }
        val settings = Preferences(app) { error("No key required") }
        assertEquals(AgentSettings(), settings.load())
        settings.save(custom.copy(endpoint = " ${custom.endpoint} "))
        assertEquals(custom, Preferences(app).load())
        assertFalse(raw.contains("secret"))
        settings.save(AgentSettings())
        assertEquals(AgentSettings(), Preferences(app).load())
        assertFalse(raw.contains("endpoint"))
        assertFalse(raw.contains("model"))
        assertEquals(listOf(Task.BATTERY, Task.CLOCK), settings.pinned())
    }

    @Test fun legacyFixedProviderCiphertextsSurviveUpgradeWithoutRewriting() {
        for (provider in listOf(Provider.OPENROUTER, Provider.DEEPSEEK)) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, fixtureKey)
            cipher.updateAAD(provider.name.encodeToByteArray())
            val legacy = cipher.iv + cipher.doFinal("old-key".encodeToByteArray())
            val secret = Base64.encodeToString(legacy, Base64.NO_WRAP)
            raw.edit(commit = true) {
                putString("provider", provider.name)
                putString("model", "previous")
                putString("secret", secret)
            }
            assertEquals(AgentSettings(provider, "previous", "old-key"), open().load())
            assertEquals(secret, raw.getString("secret", null))
        }
    }

    @Test fun changingASavedCustomUrlRequiresFreshCredentials() {
        val stored = custom.copy(key = "fixture-private-key")
        open().save(stored)
        assertEquals(stored, open().load())
        assertFalse(raw.all.values.any { it.toString().contains(stored.key) })
        raw.edit(commit = true) { putString("endpoint", "https://different.example/v1/chat/completions") }
        assertThrows(GeneralSecurityException::class.java) { open().load() }
    }

    @Test fun providerSwitchesClearOldSecretsAndCustomUrls() {
        val direct = AgentSettings(Provider.OPENAI, "gpt-4.1-mini", "fixture-openai-key")
        open().save(custom.copy(key = "fixture-private-key"))
        open().save(direct)
        assertFalse(raw.contains("endpoint"))
        assertEquals(direct, open().load())
        open().save(custom)
        assertFalse(raw.contains("secret"))
        assertEquals(custom, Preferences(app).load())
    }

    @Test fun invalidChangesDoNotReplaceExistingSettings() {
        open().save(custom)
        assertThrows(IllegalArgumentException::class.java) { open().save(custom.copy(endpoint = " ")) }
        assertThrows(IllegalArgumentException::class.java) { open().save(AgentSettings(Provider.OPENAI)) }
        assertEquals(custom, open().load())
    }

    @Test fun aPrivateCertificateTravelsOnlyWithItsSavedServer() {
        val url = "https://model-box:8080/v1/chat/completions"
        val withPin = custom.copy(endpoint = url, certificate = ServerCertificate(url, "4a".repeat(32)))
        open().save(withPin)
        assertEquals(withPin, open().load())
        assertThrows(IllegalArgumentException::class.java) {
            open().save(withPin.copy(endpoint = url.replace("model-box", "other")))
        }
        assertEquals(withPin, open().load())
        open().save(custom)
        assertFalse(raw.contains("certificate"))
        assertEquals(custom, open().load())
        open().save(withPin)
        open().save(AgentSettings())
        assertFalse(raw.contains("certificate"))
    }

    @Test fun encryptedKeysAreBoundToTheApprovedCertificate() {
        val url = "https://local-box:8080/v1/chat/completions"
        val withPin = custom.copy(endpoint = url, key = "demo-token",
            certificate = ServerCertificate(url, "ab".repeat(32)))
        open().save(withPin)
        assertEquals(withPin, open().load())
        raw.edit(commit = true) { putString("certificate", "cd".repeat(32)) }
        assertThrows(GeneralSecurityException::class.java) { open().load() }
        raw.edit(commit = true) { remove("certificate") }
        assertThrows(GeneralSecurityException::class.java) { open().load() }
    }
}
