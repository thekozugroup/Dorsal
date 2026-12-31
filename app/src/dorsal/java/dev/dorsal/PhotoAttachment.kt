package dev.dorsal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import dev.dorsal.agent.ChatImage
import dev.dorsal.agent.MAX_CHAT_IMAGE_BYTES
import dev.dorsal.agent.jpegImage
import java.io.ByteArrayOutputStream

/** Downsample and re-encode one picked image locally before it can reach a provider. */
internal fun readChatPhoto(context: Context, uri: Uri): ChatImage? {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    var scaled: Bitmap? = null
    try {
        for (quality in listOf(82, 68, 52)) {
            val out = ByteArrayOutputStream()
            if (!decoded.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
            val bytes = out.toByteArray()
            if (bytes.size <= MAX_CHAT_IMAGE_BYTES) return jpegImage(bytes)
        }
        scaled = Bitmap.createScaledBitmap(decoded, maxOf(1, decoded.width * 2 / 3),
            maxOf(1, decoded.height * 2 / 3), true)
        for (quality in listOf(78, 60)) {
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
            val bytes = out.toByteArray()
            if (bytes.size <= MAX_CHAT_IMAGE_BYTES) return jpegImage(bytes)
        }
        return null
    } finally {
        scaled?.recycle()
        decoded.recycle()
    }
}
