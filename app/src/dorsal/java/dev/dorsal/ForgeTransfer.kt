package dev.dorsal

import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.security.MessageDigest

internal class ForgeTransferError(override val message: String) : Exception(message)

/** MD5 is the firmware's on-card transfer checksum. It does not authenticate a file. */
internal fun ForgeFile.matchesDeviceChecksum(hex: String?): Boolean {
    if (hex == null || hex.length != 32) return false
    val bytes = MessageDigest.getInstance("MD5").digest(text.encodeToByteArray())
    return bytes.indices.all { i ->
        val value = bytes[i].toInt() and 0xff
        hex[2 * i].digitToIntOrNull(16) == (value shr 4) &&
            hex[2 * i + 1].digitToIntOrNull(16) == (value and 15)
    }
}

/** Only the compiled blueprint supplies the path and bytes. Never replay after a failed transfer. */
internal suspend fun RpcSession.sendForge(file: ForgeFile, beforeWrite: () -> Unit = {}): String {
    var started = false
    val uncertain = "Couldn’t verify the transfer. Check ${file.path} on your Flipper before trying again."
    try {
        submitForge(file, beforeWrite) { started = true }
        return file.path
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: DeviceStatus) {
        val message = when {
            started -> uncertain
            error.code == 5 || error.code == 7 -> "Insert a ready SD card in your Flipper."
            error.code == 4 || error.code == 13 -> "The SD card is busy. Close any open apps and try again."
            error.code == 9 -> "Your Flipper denied SD card access."
            error.code == 10 -> "Your Flipper rejected the file name. Try a different one."
            error.code == 3 || error.code == 12 -> "This firmware doesn’t support the required storage commands."
            else -> "Couldn’t prepare the SD card (error ${error.code})."
        }
        throw ForgeTransferError(message)
    } catch (_: IOException) {
        throw ForgeTransferError(if (started) uncertain else "Reconnect your Flipper and check the SD card.")
    }
}
