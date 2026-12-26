package dev.dorsal.agent

import org.json.JSONException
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
