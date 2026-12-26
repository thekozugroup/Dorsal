package dev.dorsal.agent

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URISyntaxException

private val escapedAscii = Regex("%[0-7]")
private val pathText = Regex("""[ -~\p{L}\p{M}\p{N}]*""")

/**
 * Accept an origin, a gateway API base or a complete Chat Completions / Responses URL.
 * HTTP requires loopback or a tailnet route. Map the exact localhost alias to numeric loopback
 * before showing or using the address, avoiding DNS and proxy routing.
 */
internal fun customUrl(value: String): String? {
    if (value.length !in 1..2048 || value.any(Char::isISOControl)) return null
    val input = value.trim()
    val uri = try { URI(input) } catch (_: URISyntaxException) { return null }
    val loopback = uri.scheme.equals("http", ignoreCase = true) &&
        (uri.host == "127.0.0.1" || uri.host.equals("localhost", ignoreCase = true))
    if (uri.host.isNullOrBlank() ||
        uri.rawAuthority.endsWith(':') || uri.rawUserInfo != null ||
        uri.rawQuery?.matches(Regex("api-version=[a-zA-Z0-9.-]{1,40}")) == false || uri.rawFragment != null) return null

    // OkHttp encodes Unicode when Settings saves the URL. Accept those UTF-8 bytes
    // on reload, never escaped ASCII (including dots, separators and nested escapes).
    if (escapedAscii.containsMatchIn(uri.rawPath.orEmpty())) return null
    val decoded = uri.path.orEmpty()
    if (!pathText.matches(decoded) || "//" in decoded || decoded.split('/').any { it == "." || it == ".." }) return null
    val endpoint = input.toHttpUrlOrNull() ?: return null
    if (!endpoint.isHttps && !loopback && !endpoint.isPrivateEndpoint) return null
    val base = decoded.trimEnd('/')
    val path = when {
        base.isEmpty() -> "/v1/chat/completions"
        base.endsWith("/chat/completions") || base.endsWith("/responses") -> base
        // Accept a pasted catalog URL as well as the inference route. A model path
        // such as /models/team/v1 has its own prefix and remains untouched.
        base.endsWith("/models") -> base.removeSuffix("/models") + "/chat/completions"
        base.endsWith("/chat/completion") -> base + "s"
        else -> "$base/chat/completions"
    }
    return endpoint.newBuilder().apply {
        if (loopback) host("127.0.0.1")
        // A DNS search result may include a root dot. Android omits TLS SNI
        // for such names. Keep the displayed and requested address identical.
        if (endpoint.isHttps && endpoint.host.endsWith(".ts.net.")) host(endpoint.host.dropLast(1))
    }
        .encodedPath(path).build().toString().takeIf { it.length <= 2048 }
}

private val presetModel = Regex("[A-Za-z0-9][A-Za-z0-9._:/@-]*")
private val customModel = Regex("""[\p{L}\p{M}\p{N}\p{P}\p{S} ]+""")

// Custom IDs can be local paths or display names. They are sent only as a JSON string.
internal fun Provider.acceptsModel(model: String): Boolean =
    model.length in 1..160 && model.isNotBlank() &&
        (if (this == Provider.CUSTOM) customModel else presetModel).matches(model)
