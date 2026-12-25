package dev.dorsal.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal class ModelList(val ids: List<String> = emptyList(), val hint: String = "")

/** Reads model IDs only. Manual entry works even when the gateway has no listing API. */
internal class ModelDiscovery(client: OkHttpClient? = null) {
    private val http by lazy {
        (client?.newBuilder() ?: OkHttpClient.Builder())
            .followRedirects(false)
            .followSslRedirects(false)
            // Model listing is a GET. A gateway can close an idle socket between edits.
            .retryOnConnectionFailure(true)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetch(address: String, credential: String): ModelList {
        val invalid = ModelList(hint = "Check the endpoint and API key.")
        val target = customUrl(address)?.toHttpUrl() ?: return invalid
        val base = if (target.encodedPath.endsWith("/responses"))
            target.encodedPath.removeSuffix("/responses") else target.encodedPath.removeSuffix("/chat/completions")
        // Older Azure deployment routes put the model list at the resource level.
        val azure = target.host.endsWith(".openai.azure.com")
        val catalog = if (azure && azureDeployment.matches(base)) "/openai" else base
        val url = target.newBuilder().encodedPath("$catalog/models").build()
        val key = credential.trim()
        if (credential.length > 1024 || key.any { it !in '!'..'~' } ||
            (key.isNotEmpty() && (address.contains(key) || target.toString().contains(key)))) return invalid

        val request = Request.Builder().url(url).get().apply {
            if (key.isNotEmpty()) {
                if (azure) header("api-key", key)
                else header("Authorization", "Bearer $key")
            }
        }.build()
        val call = withContext(Dispatchers.IO) {
            val transport = if (target.isHttps) http else http.newBuilder().proxy(Proxy.NO_PROXY).build()
            transport.newCall(request)
        }
        return try {
            suspendCancellableCoroutine<ModelList> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                    override fun onResponse(call: Call, response: Response) {
                        // Bound and decode on the OkHttp dispatcher, never on the UI thread.
                        continuation.resumeWith(runCatching { response.use { decode(it, key) } })
                    }
                })
            }
        } catch (_: InterruptedIOException) {
            ModelList(hint = "Model search timed out. Retry or enter an ID.")
        } catch (_: IOException) {
            ModelList(hint = "Couldn’t reach the server. Retry or enter an ID.")
        } catch (_: JSONException) {
            unavailable()
        }
    }
}

private const val MAX_BYTES = 1_048_576L
private val azureDeployment = Regex("/openai/deployments/[^/]+")
private const val MAX_MODELS = 2048
private fun unavailable() = ModelList(hint = "No model list available. Enter a model ID.")

private fun decode(response: Response, key: String): ModelList {
    if (!response.isSuccessful) return ModelList(hint = when (response.code) {
        401, 403 -> if (key.isEmpty()) "Enter an API key to see models." else "Check the API key to see models."
        404, 405 -> "This server doesn’t list models. Enter a model ID."
        429 -> "Too many requests. Retry later or enter an ID."
        in 300..399 -> "Use the final endpoint URL. Redirects are disabled."
        else -> "Couldn’t load models. Retry or enter an ID."
    })
    val body = response.body ?: return unavailable()
    if (body.contentLength() > MAX_BYTES || body.source().request(MAX_BYTES + 1))
        return ModelList(hint = "List too large. Enter a model ID.")
    val json = JSONTokener(body.source().readUtf8())
    val root = json.nextValue() as? JSONObject ?: return unavailable()
    if (json.nextClean() != '\u0000' || !root.isNull("error")) return unavailable()
    val data = root.optJSONArray("data") ?: return unavailable()
    val models = linkedSetOf<String>()
    for (index in 0 until data.length()) {
        val id = data.optJSONObject(index)?.opt("id") as? String ?: continue
        if (id != id.trim() || !Provider.CUSTOM.acceptsModel(id) || (key.isNotEmpty() && id.contains(key))) continue
        if (models.size == MAX_MODELS && id !in models)
            return ModelList(models.toList(), "Showing the first $MAX_MODELS models.")
        models.add(id)
    }
    return if (models.isEmpty()) unavailable() else ModelList(models.toList())
}
