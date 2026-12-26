package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import dev.dorsal.agent.*
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.net.SocketFactory

/** Real TLS on loopback. Neither the machine name nor an API key leaves the test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrivateServerUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val server = MockWebServer()
    private lateinit var model: DorsalModel
    private lateinit var preferences: Preferences
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val dns = object : Dns {
        override fun lookup(hostname: String) = listOf(loopback)
    }
    private val base get() = "https://studio-box:" + server.port + "/v1"
    private val endpoint get() = "$base/chat/completions"

    private fun field(text: String) = ui.onNodeWithText(text).performScrollTo()
    private fun value(text: String) =
        field(text).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun settle() {
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(1_000)
        shadowOf(Looper.getMainLooper()).idleFor(1_000, TimeUnit.MILLISECONDS)
        ui.waitForIdle()
    }

    private fun await(text: String) {
        settle()
        ui.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        settle()
    }

    private fun capture(name: String) {
        ui.waitForIdle()
        val image = ui.runOnIdle {
            val window = ui.activity.window.decorView
            Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also {
                window.draw(Canvas(it))
            }
        }
        val file = File(System.getProperty("renders"), name + "-" + Build.VERSION.SDK_INT + ".png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Before fun setup() {
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java] }
        ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); !model.saving }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        preferences = Preferences(ui.activity) { key }
        ui.runOnIdle { ReflectionHelpers.setField(model, "preferences", preferences) }
    }

    private fun connect(trust: Boolean, suffix: String? = null) {
        val subject = if (suffix == null) "studio-box" else "studio-box.$suffix"
        val leaf = HeldCertificate.Builder().commonName(subject).addSubjectAlternativeName(subject).build()
        val tls = HandshakeCertificates.Builder().heldCertificate(leaf).build()
        server.useHttps(tls.sslSocketFactory(), false)
        server.start(loopback, 0)
        val client = OkHttpClient.Builder().dns(dns)
        if (trust) {
            val store = HandshakeCertificates.Builder().addTrustedCertificate(leaf.certificate).build()
            client.sslSocketFactory(store.sslSocketFactory(), store.trustManager)
        }
        ui.runOnIdle {
            model.discovery = ModelDiscovery(client.build()) {
                VpnRoute(dns, SocketFactory.getDefault(), suffix)
            }
        }
        ui.onNodeWithContentDescription("Settings").performClick()
        field("Custom").performClick()
    }

    @After fun close() {
        if (::preferences.isInitialized) preferences.save(AgentSettings())
        server.shutdown()
    }

    @Test @Config(sdk = [26, 35], qualifiers = "w320dp-h600dp-night-xhdpi")
    fun keylessManualIdSavesFromVisibleHeaderEvenWhenCatalogIsEmpty() {
        connect(trust = true)
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        field("API endpoint").performClick().performTextReplacement("$base/models")
        field("Model ID").performClick().performTextReplacement("small-model")
        field("Refresh models").performClick()
        val explanation = "The server returned no models. You can still save your model ID."
        await(explanation)
        ui.onNodeWithText(explanation).assertIsDisplayed()
        val request = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        assertEquals("/v1/models", request.path)
        assertNull(request.getHeader("Authorization"))
        assertEquals(1, server.requestCount)
        capture("custom-manual")
        ui.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled().performClick()
        await("Try a demo")
        assertEquals(AgentSettings(Provider.CUSTOM, "small-model", endpoint = endpoint), preferences.load())
        ui.onNodeWithContentDescription("Settings").performClick()
        assertEquals(endpoint, value("API endpoint"))
        assertEquals("small-model", value("Model ID"))
        assertEquals(1, server.requestCount)
    }

    @Test @Config(sdk = [26, 35], qualifiers = "w360dp-h720dp-night-xhdpi")
    fun reviewCanBeCanceledThenSavedAndForgettingRemovesTheBoundKey() {
        connect(trust = false)
        server.enqueue(MockResponse().setBody("""{"models":[{"model":"small-model"}]}"""))
        field("API endpoint").performClick().performTextReplacement(endpoint)
        field("API key · optional").performClick().performTextReplacement("test-private-key")
        field("Refresh models").performClick()
        await("Review certificate")
        capture("custom-private")
        ui.onNodeWithText("Review certificate").assertIsDisplayed().performClick()
        ui.onNodeWithText("Verify private server").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(0, server.requestCount)
        assertNull(model.settingsDraft?.certificate)
        ui.onNodeWithText("Review certificate").performClick()
        ui.onNodeWithText("Fingerprints match").performClick()
        await("Browse 1 model")
        assertEquals(1, server.requestCount)
        assertEquals("Bearer test-private-key", server.takeRequest().getHeader("Authorization"))
        ui.onNodeWithText("Browse 1 model").assertIsDisplayed().performClick()
        field("small-model").performClick()
        ui.onNodeWithText("Save").assertIsEnabled().performClick()
        await("Try a demo")
        val profile = preferences.load()
        assertEquals("small-model", profile.model)
        assertEquals(endpoint, profile.certificate?.url)
        assertEquals("test-private-key", profile.key)
        ui.onNodeWithContentDescription("Settings").performClick()
        field("Forget server certificate").performClick()
        await("Review certificate")
        assertNull(model.settingsDraft?.certificate)
        assertEquals("", value("API key · optional"))
        assertEquals(1, server.requestCount)
        ui.onNodeWithText("Save").performClick()
        await("Try a demo")
        assertEquals(profile.copy(key = "", certificate = null), preferences.load())
    }

    @Test fun selectingTheVpnNameReleasesOldCredentialsAndRetriesKeyless() {
        connect(trust = true, suffix = "lab.ts.net")
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"tiny"},{"id":"medium"}]}"""))
        field("API endpoint").performClick().performTextReplacement(base)
        field("API key · optional").performClick().performTextReplacement("previous-test-key")
        field("Refresh models").performClick()
        val option = "Use studio-box.lab.ts.net"
        await(option)
        assertEquals(0, server.requestCount)
        ui.onNodeWithText(option).assertIsDisplayed().performClick()
        await("Browse 2 models")
        assertEquals(1, server.requestCount)
        assertNull(server.takeRequest().getHeader("Authorization"))
        assertNull(model.settingsDraft?.certificate)
        assertEquals("", value("API key · optional"))
        assertEquals(endpoint.replace("studio-box", "studio-box.lab.ts.net"), value("API endpoint"))
    }
}
