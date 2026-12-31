package dev.dorsal.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ChatImageTest {
    @Test fun acceptsOnlyBoundedImageDataUrls() {
        assertEquals("AQID", jpegImage(byteArrayOf(1, 2, 3)).dataUrl.substringAfter(','))
        assertThrows(IllegalArgumentException::class.java) { ChatImage("") }
        assertThrows(IllegalArgumentException::class.java) { ChatImage("https://example.test/photo.jpg") }
        assertThrows(IllegalArgumentException::class.java) { ChatImage("data:image/jpeg;base64,not base64!") }
        assertThrows(IllegalArgumentException::class.java) {
            ChatImage("data:image/jpeg;base64," + "A".repeat(MAX_CHAT_IMAGE_DATA_URL))
        }
        assertThrows(IllegalArgumentException::class.java) { jpegImage(ByteArray(MAX_CHAT_IMAGE_BYTES + 1)) }
    }
}
