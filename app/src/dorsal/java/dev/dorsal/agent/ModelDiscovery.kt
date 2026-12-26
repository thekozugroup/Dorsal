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
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal class ModelList(
    val ids: List<String> = emptyList(),
    val hint: String = "",
    val certificate: ServerCertificate? = null,
    val suggestedHost: String? = null
)

/** Reads model IDs only. Manual entry works even when the gateway has no listing API. */
internal class ModelDiscovery(client: OkHttpClient? = null, private val network: PrivateNetwork? = null) {
    private val http by lazy {
        (client?.newBuilder() ?: OkHttpClient.Builder())
            .followRedirects(false)
            .followSslRedirects(false)
            // Model listing is a GET. A gateway can close an idle socket between edits.
            .retryOnConnectionFailure(true)
            .callTimeout(12, TimeUnit.SECONDS)
            // Several local gateways canonicalize /models to /models/. Permit
            // that one GET on the same origin, with the same query, only once.
            .addInterceptor { chain ->
                val req = chain.request()
                val response = chain.proceed(req)
                val next = response.header("Location")
                if (!response.isRedirect || next == null || req.method != "GET" ||
                    !req.url.encodedPath.endsWith("/models")) return@addInterceptor response
                val slash = req.url.newBuilder().addPathSegment("").build()
                if (req.url.resolve(next) != slash || next !in listOf(slash.toString(), slash.encodedPath +
                        (slash.encodedQuery?.let { "?$it" } ?: ""))) return@addInterceptor response
                response.close()
                chain.proceed(req.newBuilder().url(slash).build())
            }
            .build()
    }

    suspend fun fetch(address: String, credential: String, pin: ServerCertificate? = null): ModelList {
        val invalid = ModelList(hint = "Check the endpoint and API key.")
        val target = customUrl(address)?.toHttpUrl() ?: return invalid
        if (pin != null && !pin.matches(target)) return invalid
        val base = if (target.encodedPath.endsWith("/responses"))
            target.encodedPath.removeSuffix("/responses") else target.encodedPath.removeSuffix("/chat/completions")
        // Older Azure deployment routes put the model list at the resource level.
        val azure = target.host.endsWith(".openai.azure.com")
        val catalog = if (azure && azureDeployment.matches(base)) "/openai" else base
        val url = target.newBuilder().encodedPath("$catalog/models").build()
        val key = credential.trim()
        if (credential.length > 1024 || key.any { it !in '!'..'~' } ||
            (key.isNotEmpty() && (address.contains(key) || target.toString().contains(key)))) return invalid

        val request = Request.Builder().url(url).header("Accept", "application/json").get().apply {
            if (key.isNotEmpty()) {
                if (azure) header("api-key", key)
                else header("Authorization", "Bearer $key")
            }
        }.build()
        val route = try {
            withContext(Dispatchers.IO) { target.route(network) }
        } catch (failure: IOException) {
            return ModelList(hint = failure.endpointHint(target.isPrivateEndpoint, pin != null))
        }
        return try {
            val call = withContext(Dispatchers.IO) { route.client(http, pin).newCall(request) }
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
        } catch (failure: IOException) {
            val review = if (failure.invalidCertificate() && pin == null && target.canVerifyLeaf)
                try { reviewCertificate(route.client(http, null), target) } catch (_: IOException) { null }
            else null
            ModelList(hint = failure.endpointHint(target.isPrivateEndpoint, pin != null), certificate = review,
                suggestedHost = if (pin == null) route.suggestedHost else null)
        } catch (_: SecurityException) {
            ModelList(hint = "Android blocked this connection. Check network access and Tailscale app settings.")
        } catch (_: JSONException) {
            unavailable()
        }
    }
}

private const val MAX_BYTES = 1_048_576L
private val azureDeployment = Regex("/openai/deployments/[^/]+")
private const val MAX_MODELS = 2048
private fun unavailable() = ModelList(hint = "No model list available. You can still save your model ID.")

private fun decode(response: Response, key: String): ModelList {
    if (!response.isSuccessful) return ModelList(hint = when (response.code) {
        401, 403 -> if (key.isEmpty()) "Enter an API key to see models." else "Check the API key to see models."
        404, 405 -> "This server doesn’t list models. You can still save your model ID."
        429 -> "Too many requests. Try again later or save your model ID."
        in 300..399 -> "Use the final endpoint URL. Redirects are disabled."
        else -> "Couldn’t load models. Retry or save your model ID."
    })
    val body = response.body ?: return unavailable()
    if (body.contentLength() > MAX_BYTES || body.source().request(MAX_BYTES + 1))
        return ModelList(hint = "List too large. You can still save your model ID.")
    val text = body.source().readUtf8().removePrefix("\uFEFF")
    if (text.trimStart().startsWith('<')) return ModelList(
        hint = "This is a web page. Use your server’s API address or enter a model ID.")
    val json = providerJson(text)
    val root = json.nextValue()
    if (json.nextClean() != '\u0000') return unavailable()
    // Prefer OpenAI IDs. Local gateways may expose a models array or bare
    // list instead. Do not mistake a display name in an OpenAI row for its ID.
    val data = when (root) {
        is JSONObject -> {
            if (!root.isNull("error")) return unavailable()
            root.optJSONArray("data")?.takeIf { it.length() != 0 }
                ?: root.optJSONArray("models") ?: root.optJSONArray("data")
        }
        is org.json.JSONArray -> root
        else -> null
    } ?: return unavailable()
    if (data.length() == 0) return ModelList(hint = "The server returned no models. You can still save your model ID.")
    val native = root !is JSONObject || root.optJSONArray("models") === data
    val models = linkedSetOf<String>()
    for (index in 0 until data.length()) {
        val row = data.opt(index)
        val id = when (row) {
            is String -> row
            is JSONObject -> (row.opt("id") as? String) ?: (row.opt("model") as? String)
                ?: if (native) row.opt("name") as? String else null
            else -> null
        } ?: continue
        if (id != id.trim() || !Provider.CUSTOM.acceptsModel(id) || (key.isNotEmpty() && id.contains(key))) continue
        if (models.size == MAX_MODELS && id !in models)
            return ModelList(models.toList(), "Showing the first $MAX_MODELS models.")
        models.add(id)
    }
    return if (models.isEmpty()) unavailable() else ModelList(models.toList())
}
