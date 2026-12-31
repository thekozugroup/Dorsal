package dev.dorsal.agent

import java.util.Base64

internal const val MAX_CHAT_IMAGE_BYTES = 850_000
internal const val MAX_CHAT_IMAGE_DATA_URL = 1_200_000

/** A single image attached to the next model message. It is never added to saved history. */
internal data class ChatImage(val dataUrl: String) {
    init {
        val prefix = listOf("data:image/jpeg;base64,", "data:image/png;base64,", "data:image/webp;base64,")
            .firstOrNull { dataUrl.startsWith(it) }
        require(prefix != null && dataUrl.length <= MAX_CHAT_IMAGE_DATA_URL)
        val payload = dataUrl.substring(prefix.length)
        require(payload.isNotEmpty() && payload.all {
            it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '='
        })
    }
}

internal fun jpegImage(bytes: ByteArray): ChatImage {
    require(bytes.size in 1..MAX_CHAT_IMAGE_BYTES)
    return ChatImage("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes))
}
