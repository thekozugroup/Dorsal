package dev.dorsal.agent.conversation

import dev.dorsal.agent.PrivateNetwork
import dev.dorsal.agent.ServerCertificate
import dev.dorsal.agent.customUrl
import dev.dorsal.agent.endpointHint
import dev.dorsal.agent.isPrivateEndpoint
import dev.dorsal.agent.providerJson
import dev.dorsal.agent.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal const val MAX_TEXT_CHARS = 32_768
internal const val MAX_REPLY_BYTES = 131_072L
internal const val MAX_REPLY_CHARS = MAX_REPLY_BYTES.toInt()
internal const val MAX_TOOL_CALLS = 16
internal const val MAX_ID_CHARS = 256
internal const val MAX_ARGUMENT_CHARS = 32_768
internal const val MAX_SCHEMA_FIELDS = 100
internal const val MAX_MODEL_CHARS = 160
internal const val MAX_URL_CHARS = 2_048
internal const val MAX_SECRET_CHARS = 1_024
internal const val MAX_OUTPUT_TOKENS = 2_048
internal const val MAX_OUTPUT_ITEMS = 128
internal const val MAX_JSON_DEPTH = 48
internal const val MAX_HISTORY_MESSAGES = 40
private const val DEFAULT_MAX_HISTORY_MESSAGES = 20

private fun validId(value: String): Boolean =
    value.isNotBlank() && value.length <= MAX_ID_CHARS && value.none(Char::isISOControl)

private fun parseObject(text: String): JSONObject {
    val tokener = providerJson(text)
    val value = tokener.nextValue()
    if (tokener.nextClean() != '\u0000' || value !is JSONObject) throw JSONException("Expected a JSON object")
    return value
}

private fun String.withoutKey(key: String) {
    require(key.isEmpty() || !contains(key)) { "Remove the API key from request fields" }
}

private fun ConversationToolCall.withoutKey(key: String) {
    id.withoutKey(key)
    name.withoutKey(key)
    arguments.withoutKey(key)
    // Arguments are JSON inside a string. Escapes can hide a key until the tool parses it.
    if (key.isEmpty() || '\\' !in arguments) return
    fun checkValue(value: Any?) {
        when (value) {
            is String -> value.withoutKey(key)
            is JSONArray -> for (i in 0 until value.length()) checkValue(value.opt(i))
            is JSONObject -> for (field in value.keys()) {
                field.withoutKey(key)
                checkValue(value.opt(field))
            }
        }
    }
    checkValue(parseObject(arguments))
}

// Bound the tree before JSONObject.toString() recurses, including cyclic caller-owned schemas.
private fun JSONObject.checkedSchema(key: String): JSONObject {
    var remaining = MAX_ARGUMENT_CHARS
    fun visit(value: Any?, depth: Int) {
        require(depth <= MAX_JSON_DEPTH && --remaining >= 0) { "Tool schema is too large" }
        when (value) {
            is JSONObject -> {
                require(value.length() <= MAX_SCHEMA_FIELDS) { "Tool schema has too many fields" }
                for (name in value.keys()) {
                    visit(name, depth)
                    visit(value.opt(name), depth + 1)
                }
            }
            is JSONArray -> for (i in 0 until value.length()) visit(value.opt(i), depth + 1)
            is String -> {
                remaining -= value.length
                require(remaining >= 0) { "Tool schema is too large" }
                value.withoutKey(key)
            }
            else -> require(value == null || value === JSONObject.NULL || value is Boolean || value is Number) {
                "Invalid tool schema"
            }
        }
    }
    visit(this, 1)
    try {
        val text = toString()
        require(text.length <= MAX_ARGUMENT_CHARS) { "Tool schema is too large" }
        return parseObject(text)
    } catch (_: JSONException) {
        throw IllegalArgumentException("Invalid tool schema")
    }
}

/** A message that can be sent back to either supported conversation API. */
data class ConversationMessage internal constructor(
    val role: Role,
    val content: String,
    val toolCallId: String? = null,
    val toolCalls: List<ConversationToolCall> = emptyList()
) {
    enum class Role { USER, ASSISTANT, TOOL }

    init {
        require(content.length <= MAX_TEXT_CHARS) { "Message content exceeds $MAX_TEXT_CHARS characters" }
        require(role != Role.TOOL || validId(toolCallId.orEmpty())) { "Tool messages require a valid tool call id" }
        require(role == Role.TOOL || toolCallId == null) { "Only tool messages may contain a tool call id" }
        require(role == Role.ASSISTANT || toolCalls.isEmpty()) { "Only assistant messages may contain tool calls" }
        require(toolCalls.size <= MAX_TOOL_CALLS) { "Too many tool calls in one message" }
        require(toolCalls.map { it.id }.toSet().size == toolCalls.size) { "Tool call ids must be unique" }
    }

    internal fun toJson(): JSONObject = when (role) {
        Role.USER -> JSONObject().put("role", "user").put("content", content)
        Role.ASSISTANT -> JSONObject().put("role", "assistant").put(
            "content", if (content.isEmpty()) JSONObject.NULL else content
        ).apply {
            if (toolCalls.isNotEmpty()) put("tool_calls", JSONArray(toolCalls.map { it.toJson() }))
        }
        Role.TOOL -> JSONObject().put("role", "tool").put("tool_call_id", toolCallId)
            .put("content", content)
    }

    companion object {
        fun user(content: String) = ConversationMessage(Role.USER, content)
        fun assistant(content: String = "", toolCalls: List<ConversationToolCall> = emptyList()) =
            ConversationMessage(Role.ASSISTANT, content, toolCalls = toolCalls)
        fun tool(toolCallId: String, content: String) =
            ConversationMessage(Role.TOOL, content, toolCallId = toolCallId)
    }
}

data class ConversationToolCall internal constructor(
    val id: String,
    val name: String,
    val arguments: String
) {
    init {
        require(validId(id) && validId(name)) { "Invalid tool call id or name" }
        require(arguments.length <= MAX_ARGUMENT_CHARS) { "Tool arguments are too large" }
        try {
            parseObject(arguments)
        } catch (_: JSONException) {
            throw IllegalArgumentException("Tool arguments must be a JSON object")
        }
    }

    internal fun toJson() = JSONObject().put("id", id).put("type", "function")
        .put("function", JSONObject().put("name", name).put("arguments", arguments))

    companion object {
        fun create(id: String, name: String, arguments: String = "{}") =
            ConversationToolCall(id, name, arguments)
    }
}

data class ConversationToolDefinition(
    val name: String,
    val description: String = "",
    val parameters: JSONObject = JSONObject().put("type", "object")
        .put("properties", JSONObject()).put("additionalProperties", false)
) {
    init {
        require(validId(name)) { "Invalid tool name" }
        require(description.length <= MAX_TEXT_CHARS) { "Tool description is too large" }
        parameters.checkedSchema("")
    }

    internal fun toJson(responsesApi: Boolean, key: String): JSONObject {
        name.withoutKey(key)
        description.withoutKey(key)
        val function = JSONObject().put("name", name).put("description", description)
            .put("parameters", parameters.checkedSchema(key))
        return if (responsesApi) function.put("type", "function")
            else JSONObject().put("type", "function").put("function", function)
    }
}

data class ConversationEndpoint(
    val chatCompletionsUrl: String,
    val responsesUrl: String? = null,
    val apiKey: String = ""
) {
    override fun toString() = "ConversationEndpoint"

    init {
        require(apiKey.length <= MAX_SECRET_CHARS && apiKey.all { it in '!'..'~' }) { "Invalid API key" }
    }

    internal val chat = target(chatCompletionsUrl, "/chat/completions")
    internal val responses = responsesUrl?.let { target(it, "/responses") }

    init {
        // One API key must never be sent to two different origins.
        val other = responses
        if (apiKey.isNotEmpty() && other != null) {
            require(chat.scheme == other.scheme && chat.host == other.host && chat.port == other.port) {
                "API key requires same-origin endpoints"
            }
        }
    }

    private fun target(value: String, suffix: String): HttpUrl {
        value.withoutKey(apiKey)
        val url = requireNotNull(customUrl(value)) { "Invalid endpoint" }.toHttpUrl()
        require(url.encodedPath.endsWith(suffix)) { "Wrong endpoint for API" }
        url.toString().withoutKey(apiKey)
        return url
    }
}

data class ConversationReply(
    val text: String,
    val toolCalls: List<ConversationToolCall>
)

class ConversationFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Client for a future chat loop. It returns validated calls; the caller executes local tools. */
class ConversationClient(
    private val endpoint: ConversationEndpoint,
    private val model: String,
    client: OkHttpClient? = null,
    private val maxHistoryMessages: Int = DEFAULT_MAX_HISTORY_MESSAGES
) {
    internal var network: PrivateNetwork? = null
    internal var certificate: ServerCertificate? = null

    private val http = (client ?: OkHttpClient()).newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    init {
        require(model.isNotBlank() && model.length <= MAX_MODEL_CHARS && model.none(Char::isISOControl)) { "Invalid model" }
        model.withoutKey(endpoint.apiKey)
        require(maxHistoryMessages in 1..MAX_HISTORY_MESSAGES) { "Invalid history bound" }
    }

    private fun boundedHistory(history: List<ConversationMessage>): List<ConversationMessage> {
        require(history.size in 1..MAX_HISTORY_MESSAGES) { "Invalid conversation history size" }
        val key = endpoint.apiKey
        val pending = mutableSetOf<String>()
        val messages = history.map { message ->
            message.content.withoutKey(key)
            if (message.role == ConversationMessage.Role.TOOL) {
                require(pending.remove(message.toolCallId)) { "Unexpected tool result" }
            } else {
                require(pending.isEmpty()) { "Missing tool result" }
                require(message.content.isNotBlank() || message.toolCalls.isNotEmpty()) { "Empty message" }
            }
            val snapshot = message.copy(toolCalls = message.toolCalls.toList())
            for (call in snapshot.toolCalls) {
                call.withoutKey(key)
                pending.add(call.id)
            }
            snapshot
        }
        require(pending.isEmpty()) { "Missing tool result" }
        val kept = messages.takeLast(maxHistoryMessages).dropWhile { it.role == ConversationMessage.Role.TOOL }
        require(kept.isNotEmpty()) { "History bound cannot fit the latest tool exchange" }
        return kept
    }

    suspend fun send(
        history: List<ConversationMessage>,
        tools: List<ConversationToolDefinition> = emptyList(),
        responsesApi: Boolean = false
    ): ConversationReply = withContext(Dispatchers.IO) {
        val boundedHistory = boundedHistory(history)
        require(tools.size <= MAX_TOOL_CALLS) { "Too many tools" }
        val offered = mutableSetOf<String>()
        val definitions = tools.map { tool ->
            require(offered.add(tool.name)) { "Tool names must be unique" }
            tool.toJson(responsesApi, endpoint.apiKey)
        }
        val target = if (responsesApi) requireNotNull(endpoint.responses) { "Missing Responses endpoint" }
            else endpoint.chat
        val openAI = target.host == "api.openai.com" || target.host.endsWith(".openai.azure.com")
        val request = Request.Builder().url(target)
            .apply {
                if (endpoint.apiKey.isNotEmpty()) {
                    if (target.host.endsWith(".openai.azure.com")) header("api-key", endpoint.apiKey)
                    else header("Authorization", "Bearer ${endpoint.apiKey}")
                }
            }
            .post(payload(boundedHistory, definitions, responsesApi, openAI).toRequestBody("application/json".toMediaType()))
            .build()
        try {
            // Private endpoints can use the VPN; loopback stays on the phone.
            val client = target.route(network).client(http, certificate, inference = true)
            val reply = decode(client.newCall(request).readReply(), responsesApi)
            reply.text.withoutKey(endpoint.apiKey)
            reply.toolCalls.forEach { it.withoutKey(endpoint.apiKey) }
            if (reply.toolCalls.any { it.name !in offered } ||
                (reply.text.isBlank() && reply.toolCalls.isEmpty())) invalidReply()
            reply
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: InterruptedIOException) {
            throw ConversationFailure("The model service timed out.")
        } catch (error: IOException) {
            if (target.isPrivateEndpoint) throw ConversationFailure(
                error.endpointHint(privateHost = true, pinned = certificate != null, lookup = false))
            throw ConversationFailure("Couldn’t reach the model service.")
        } catch (_: SecurityException) {
            throw ConversationFailure("Android blocked this connection.")
        } catch (_: JSONException) {
            throw ConversationFailure("The model returned an invalid response.")
        } catch (failure: ConversationFailure) {
            throw failure
        } catch (_: IllegalArgumentException) {
            invalidReply()
        }
    }

    private fun payload(
        history: List<ConversationMessage>,
        tools: List<JSONObject>,
        responsesApi: Boolean,
        openAI: Boolean
    ): String {
        if (responsesApi) {
            val input = JSONArray()
            for (message in history) {
                when (message.role) {
                    ConversationMessage.Role.USER -> input.put(JSONObject().put("type", "message")
                        .put("role", "user").put("content", JSONArray().put(JSONObject()
                            .put("type", "input_text").put("text", message.content))))
                    ConversationMessage.Role.ASSISTANT -> {
                        if (message.content.isNotEmpty()) input.put(JSONObject().put("type", "message")
                            .put("role", "assistant").put("content", JSONArray().put(JSONObject()
                                .put("type", "output_text").put("text", message.content))))
                        for (call in message.toolCalls) input.put(JSONObject().put("type", "function_call")
                            .put("call_id", call.id).put("name", call.name).put("arguments", call.arguments))
                    }
                    ConversationMessage.Role.TOOL -> input.put(JSONObject().put("type", "function_call_output")
                        .put("call_id", message.toolCallId).put("output", message.content))
                }
            }
            return JSONObject().put("model", model).put("input", input)
                .put("tools", JSONArray(tools))
                .put("store", false).put("stream", false).put("max_output_tokens", MAX_OUTPUT_TOKENS).toString()
        }
        return JSONObject().put("model", model).put("messages", JSONArray(history.map { it.toJson() }))
            .put("tools", JSONArray(tools))
            .put("tool_choice", if (tools.isEmpty()) "none" else "auto")
            .put("stream", false)
            // OpenAI reasoning models require max_completion_tokens; other providers
            // reject it and expect max_tokens.
            .put(if (openAI) "max_completion_tokens" else "max_tokens", MAX_OUTPUT_TOKENS).toString()
    }

    private suspend fun Call.readReply(): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (!it.isSuccessful) throw ConversationFailure(httpError(it.code))
                        val body = it.body ?: throw ConversationFailure("The model returned an empty response.")
                        // Bound declared and chunked/decompressed response bodies.
                        if (body.contentLength() > MAX_REPLY_BYTES ||
                            body.source().request(MAX_REPLY_BYTES + 1)
                        ) throw ConversationFailure("The model response is too large.")
                        body.source().readUtf8()
                    }
                })
            }
        })
    }

    private fun decode(reply: String, responsesApi: Boolean): ConversationReply {
        val root = parseObject(reply)
        if (!root.isNull("error")) throw ConversationFailure("The model returned an error response.")
        return if (responsesApi) decodeResponses(root) else decodeChat(root)
    }

    private fun decodeChat(root: JSONObject): ConversationReply {
        val choices = root.optJSONArray("choices") ?: throw invalidReply()
        if (choices.length() != 1) throw invalidReply()
        val choice = choices.getJSONObject(0)
        val message = choice.optJSONObject("message") ?: throw invalidReply()
        if (message.opt("role") != "assistant") throw invalidReply()
        val finish = choice.opt("finish_reason") as? String ?: invalidReply()
        if (finish == "length") throw ConversationFailure("The model reached its token limit.")
        if (finish != "stop" && finish != "tool_calls") throw invalidReply()
        val content = when (val value = message.opt("content")) {
            null, JSONObject.NULL -> ""
            is String -> value
            else -> throw invalidReply()
        }
        if (content.length > MAX_TEXT_CHARS) throw ConversationFailure("The model response is too large.")
        val callsJson = if (message.isNull("tool_calls")) JSONArray() else message.getJSONArray("tool_calls")
        if (callsJson.length() > MAX_TOOL_CALLS) throw invalidReply()
        val ids = mutableSetOf<String>()
        val calls = List(callsJson.length()) { index ->
            val call = callsJson.getJSONObject(index)
            val id = call.opt("id") as? String ?: invalidReply()
            val function = call.optJSONObject("function") ?: throw invalidReply()
            val name = function.opt("name") as? String ?: invalidReply()
            val arguments = function.opt("arguments") as? String ?: invalidReply()
            if (!ids.add(id) || call.opt("type") != "function") invalidReply()
            ConversationToolCall(id, name, arguments)
        }
        if ((finish == "tool_calls") != (calls.isNotEmpty())) throw invalidReply()
        return ConversationReply(content, calls)
    }

    private fun decodeResponses(root: JSONObject): ConversationReply {
        if (root.opt("status") != "completed") throw invalidReply()
        val output = root.optJSONArray("output") ?: throw invalidReply()
        if (output.length() > MAX_OUTPUT_ITEMS) throw invalidReply()
        val ids = mutableSetOf<String>()
        val text = StringBuilder()
        val calls = mutableListOf<ConversationToolCall>()
        for (index in 0 until output.length()) {
            val item = output.getJSONObject(index)
            when (item.opt("type")) {
                "message" -> {
                    if (item.opt("role") != "assistant") throw invalidReply()
                    if (item.has("status") && item.opt("status") != "completed") invalidReply()
                    val content = item.optJSONArray("content") ?: throw invalidReply()
                    for (partIndex in 0 until content.length()) {
                        val part = content.getJSONObject(partIndex)
                        val type = part.opt("type") as? String ?: invalidReply()
                        if (type != "output_text") continue
                        val value = part.opt("text") as? String ?: invalidReply()
                        if (value.length > MAX_TEXT_CHARS || text.length + value.length > MAX_TEXT_CHARS) {
                            throw ConversationFailure("The model response is too large.")
                        }
                        text.append(value)
                    }
                }
                "function_call" -> {
                    if (item.has("status") && item.opt("status") != "completed") throw invalidReply()
                    val id = item.opt("call_id") as? String ?: invalidReply()
                    val name = item.opt("name") as? String ?: invalidReply()
                    val arguments = item.opt("arguments") as? String ?: invalidReply()
                    if (!ids.add(id) || calls.size >= MAX_TOOL_CALLS) invalidReply()
                    calls += ConversationToolCall(id, name, arguments)
                }
                "reasoning" -> Unit
                else -> throw invalidReply()
            }
        }
        return ConversationReply(text.toString(), calls)
    }

    private fun invalidReply(): Nothing = throw ConversationFailure("The model returned an invalid response.")

    private fun httpError(code: Int): String = when (code) {
        in 300..399 -> "The model service redirected the request. Use the final API endpoint."
        401, 403 -> "Access denied. Check the API key."
        402 -> "The model provider needs more credit."
        429 -> "Too many requests. Try again later."
        404 -> "Check the API endpoint and model."
        400, 422 -> "The model or request is not supported."
        else -> "The model service is unavailable."
    }
}

/** Redact configured secrets and common credential fields before logging or displaying values. */
fun redactSecrets(value: String, vararg secrets: String): String {
    var redacted = value
    for (secret in secrets.filter { it.isNotEmpty() }.sortedByDescending { it.length }) {
        redacted = redacted.replace(secret, "[REDACTED]")
    }
    val authorization = Regex("(?i)(\\b\"?authorization\"?\\s*[:=]\\s*\"?)(?:(bearer|basic)\\s+)?([^\"\\s,}&]+)")
    redacted = authorization.replace(redacted) { match ->
        match.groupValues[1] + match.groupValues[2].let { if (it.isEmpty()) "" else "$it " } + "[REDACTED]"
    }
    val credential = Regex("(?i)((\"?(?:api[_-]?key|access[_-]?token|token|secret)\"?\\s*[:=]\\s*)\"?)([^\"\\s,}&]+)")
    redacted = credential.replace(redacted) { match ->
        match.groupValues[1] + "[REDACTED]"
    }
    return Regex("(?i)(\\bBearer\\s+)([^\"\\s,}&]+)").replace(redacted) { match ->
        match.groupValues[1] + "[REDACTED]"
    }
}
