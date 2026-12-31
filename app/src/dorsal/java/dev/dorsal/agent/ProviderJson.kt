package dev.dorsal.agent

import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Android's JSONTokener parses arrays and objects recursively. Limit nesting
 * before invoking it, even on a small response. Leave syntax checks to the
 * parser, and refuse its non-JSON quoting and comment extensions so that both
 * passes agree about which brackets are part of a string.
 */
internal fun providerJson(text: String): JSONTokener {
    var depth = 0
    var insideString = false
    var escaped = false
    for (ch in text) {
        if (insideString) {
            when {
                escaped -> escaped = false
                ch == '\\' -> escaped = true
                ch == '"' -> insideString = false
            }
        } else when (ch) {
            '"' -> insideString = true
            '[', '{' -> if (++depth > 48) throw JSONException("Too many nested values")
            ']', '}' -> if (--depth < 0) throw JSONException("Unbalanced JSON")
            '/', '#', '\'', '\u0000' -> throw JSONException("Invalid JSON")
        }
    }
    if (depth != 0 || insideString) throw JSONException("Incomplete JSON")
    return JSONTokener(text)
}

private val contextCodes = setOf("context_length_exceeded", "max_context_length_exceeded",
    "context_window_exceeded", "prompt_too_long", "input_too_long")

internal fun JSONObject.isContextRejection(): Boolean {
    val error = optJSONObject("error") ?: this
    return error.optString("code") in contextCodes || error.optString("type") in contextCodes
}

internal fun Response.isContextRejection(): Boolean {
    if (code == 413) return true
    if (code != 400 && code != 422) return false
    val source = body?.source() ?: return false
    if (source.request(4097)) return false
    return try {
        val json = providerJson(source.readUtf8())
        val result = (json.nextValue() as? JSONObject)?.isContextRejection() == true
        result && json.nextClean() == '\u0000'
    } catch (_: JSONException) { false }
}
