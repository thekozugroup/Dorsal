package dev.dorsal.agent

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class ChatStreaming(client: OkHttpClient? = null, private val network: PrivateNetwork? = null) {
    private val http by lazy {
        (client?.newBuilder() ?: OkHttpClient.Builder())
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    suspend fun reply(
        turns: List<Pair<String, String>>, question: String, settings: AgentSettings,
        extraProtectedSecret: String = "",
        image: ChatImage? = null,
        onText: suspend (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val provider = settings.provider
        val model = settings.model.trim().ifEmpty { provider.defaultModel }
        val key = settings.key.trim()
        val endpoint = when (provider) {
            Provider.OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions"
            Provider.OPENAI -> "https://api.openai.com/v1/chat/completions"
            Provider.DEEPSEEK -> "https://api.deepseek.com/chat/completions"
            Provider.CUSTOM -> customUrl(settings.endpoint) ?: throw PlanningFailure("Check the API endpoint in Settings.")
            Provider.OFFLINE -> throw PlanningFailure("Select a provider in Settings.")
        }
        if (key.isEmpty() && provider != Provider.CUSTOM) throw PlanningFailure("Add a ${provider.title} key in Settings.")
        if (key.length > 1_024 || key.any { it !in '!'..'~' })
            throw PlanningFailure("Check your ${provider.title} key in Settings.")
        if (!provider.acceptsModel(model)) throw PlanningFailure("Check the model name in Settings.")
        if (turns.size > 40 || question.isBlank() || question.length > MAX_TEXT ||
            turns.any { (role, text) -> role !in listOf("user", "assistant") || text.length > MAX_TEXT })
            throw PlanningFailure("This conversation is too long or contains invalid messages.")
        val protected = listOf(key, extraProtectedSecret.trim()).filter(String::isNotEmpty).distinct()
        if (protected.any { it.length > 1_024 }) throw PlanningFailure("Check the API key in Settings.")
        if (protected.any { secret -> listOf(settings.endpoint, endpoint, model, question).any { secret in it } ||
                turns.any { secret in it.second } })
            throw PlanningFailure("Remove the API key from the conversation or provider settings.", false)

        val target = endpoint.toHttpUrl()
        val responses = target.encodedPath.endsWith("/responses")
        val azure = target.host.endsWith(".openai.azure.com")
        val messages = JSONArray()
        val system = CHAT_SYSTEM_PROMPT + "\n\n" + flipperCapabilities()
        if (!responses) messages.put(JSONObject().put("role", "system").put("content", system))
        for ((role, text) in turns) messages.put(JSONObject().put("role", role).put("content", text))
        val content: Any = if (image == null) question else JSONArray()
            .put(JSONObject().put("type", if (responses) "input_text" else "text").put("text", question))
            .put(JSONObject().put("type", if (responses) "input_image" else "image_url").put("image_url",
                if (responses) image.dataUrl else JSONObject().put("url", image.dataUrl)))
        messages.put(JSONObject().put("role", "user").put("content", content))
        val body = JSONObject().put("model", model).put("stream", true)
            .put(if (responses) "input" else "messages", messages)
            .put(if (responses) "max_output_tokens" else if (azure || provider == Provider.OPENAI ||
                target.host == "api.openai.com") "max_completion_tokens" else "max_tokens", 2_048)
        if (responses || provider == Provider.OPENAI) body.put("store", false)
        if (responses) body.put("instructions", system)
        val request = Request.Builder().url(target).header("Accept", "text/event-stream").apply {
            if (key.isNotEmpty()) {
                if (azure) header("api-key", key) else header("Authorization", "Bearer $key")
            }
        }.post(body.toString().toRequestBody("application/json".toMediaType())).build()

        try {
            val routed = if (provider == Provider.CUSTOM)
                target.route(network).client(http, settings.certificate, inference = true) else http
            val call = routed.newCall(request)
            coroutineScope {
                // Keep cancellation wired to the socket even while an IO thread waits for the next line.
                val cancelSocket = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { call.cancel() }
                }
                try {
                    ensureActive()
                    call.execute().use { response ->
                        if (!response.isSuccessful && response.isContextRejection()) throw contextLimit(retryWithoutHistory = true)
                        if (response.code == 429) throw PlanningFailure("The provider is rate limiting requests. Try again later.")
                        if (!response.isSuccessful) throw PlanningFailure("${provider.title} returned HTTP ${response.code}.")
                        val source = response.body?.source() ?: invalidChatReply()
                        source.readChat(responses, protected) { text -> ensureActive(); onText(text) }
                    }
                } finally {
                    cancelSocket.cancel()
                }
            }
        } catch (_: InterruptedIOException) {
            ensureActive()
            throw PlanningFailure("${provider.title} timed out.")
        } catch (error: IOException) {
            ensureActive()
            if (provider == Provider.CUSTOM) throw PlanningFailure(
                error.endpointHint(target.isPrivateEndpoint, settings.certificate != null, lookup = false))
            throw PlanningFailure("Couldn’t reach ${provider.title}.")
        } catch (_: SecurityException) {
            throw PlanningFailure("Android blocked this connection. Check network access in Settings.")
        } catch (_: JSONException) {
            invalidChatReply()
        }
    }
}

private const val MAX_TEXT = 32_768
private const val MAX_STREAM_BYTES = 524_288L
private const val CHAT_SYSTEM_PROMPT = "You are Dorsal, a friendly assistant that helps people use a Flipper Zero. " +
    "Keep answers clear and concise, use simple everyday words, and avoid jargon unless the user used it first. " +
    "In this chat you cannot execute device actions; when a device task is needed, explain the next simple step and " +
    "let the person use the Flipper tools or approve an action. If a clear photo would help identify something, ask " +
    "the person to attach one with Add photo. Never claim you ran a device action or saw an image that was not provided."
private fun invalidChatReply(): Nothing = throw PlanningFailure("The provider returned an incomplete or invalid chat reply.")

private suspend fun BufferedSource.readChat(
    responses: Boolean, protected: List<String>, onText: suspend (String) -> Unit
): String {
    val text = StringBuilder()
    val data = StringBuilder()
    var published = 0
    var remaining = MAX_STREAM_BYTES
    var completed = false
    while (remaining > 0 && !exhausted()) {
        val line = try { readUtf8LineStrict(remaining - 1) }
        catch (_: java.io.EOFException) { invalidChatReply() }
        // Count both CRLF bytes conservatively, including for an LF-only stream.
        remaining -= line.toByteArray(Charsets.UTF_8).size + 2L
        if (remaining < 0) invalidChatReply()
        if (line.startsWith("data:")) {
            if (data.isNotEmpty()) data.append('\n')
            data.append(line.removePrefix("data:").removePrefix(" "))
        }
        if (line.isNotEmpty() || data.isEmpty()) continue
        val event = data.toString()
        data.clear()
        if (!responses && event == "[DONE]") {
            completed = true
            break
        }
        val json = providerJson(event)
        val frame = json.nextValue() as? JSONObject ?: invalidChatReply()
        if (json.nextClean() != '\u0000') invalidChatReply()
        if (frame.isContextRejection() || frame.optJSONObject("response")?.isContextRejection() == true) throw contextLimit()
        if (!frame.isNull("error")) invalidChatReply()
        val delta = if (responses) {
            when (frame.optString("type")) {
                "response.completed" -> {
                    completed = true
                    break
                }
                "response.incomplete" -> {
                    if (frame.optJSONObject("response")?.optJSONObject("incomplete_details")?.opt("reason") ==
                        "max_output_tokens") throw outputLimit()
                    invalidChatReply()
                }
                "response.failed", "error" -> invalidChatReply()
                "response.output_text.delta" -> frame.opt("delta") as? String ?: invalidChatReply()
                else -> null
            }
        } else {
            val choice = frame.optJSONArray("choices")?.optJSONObject(0)
            when (choice?.opt("finish_reason")) {
                null, JSONObject.NULL, "stop" -> Unit
                "length" -> throw outputLimit()
                "content_filter" -> throw PlanningFailure("The provider filtered the reply.")
                else -> invalidChatReply()
            }
            choice?.optJSONObject("delta")?.opt("content") as? String
        }
        if (!delta.isNullOrEmpty()) {
            if (text.length + delta.length > MAX_TEXT) invalidChatReply()
            text.append(delta)
            if (protected.any { text.indexOf(it, published) >= 0 })
                throw PlanningFailure("The provider returned sensitive text.", false)
            // Never publish a suffix that could become a key when the next event arrives.
            val held = protected.maxOfOrNull { secret ->
                var length = minOf(secret.length - 1, text.length - published)
                while (length > 0 && (0 until length).any { text[text.length - length + it] != secret[it] }) length--
                length
            } ?: 0
            val safe = text.length - held
            if (safe > published) {
                onText(text.substring(0, safe))
                published = safe
            }
        }
    }
    if (!completed || text.isBlank()) invalidChatReply()
    return text.toString().also { if (published < it.length) onText(it) }
}
