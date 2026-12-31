package dev.dorsal

import dev.dorsal.agent.normalizedCommand

internal sealed interface InstalledApp {
    val variants: Int
    fun path(variant: Int): String
}

// Separately installed; deliberately not a chat command or catalog entry.
internal object DorsalBridge : InstalledApp {
    override val variants = 1
    override fun path(variant: Int): String {
        require(variant == 0)
        return "/ext/apps/Tools/dorsal_bridge.fap"
    }
}

/** Fixed RPC-mode NFC app; the compact test image must be installed at this path. */
internal object NfcApp : InstalledApp {
    override val variants = 1
    override fun path(variant: Int): String {
        require(variant == 0)
        return "/ext/apps/NFC/nfc.fap"
    }
}

/**
 * Paths are the Flipper catalog category + application alias or a verified bundled FAP.
 * See docs/APPS.md. Nothing from a chat message becomes a filename or argument.
 */
internal enum class CatalogApp(
    val title: String,
    val category: String,
    val info: String,
    private val alias: String?,
    private val alternate: String? = null
) : InstalledApp {
    SNAKE("Snake", "Games", "Open Snake 2.0 or the bundled Snake Game.", "snake20", "Games/snake_game"),
    FLAPPY_BIRD("Flappy Bird", "Games", "Open the installed arcade game.", "flappy_bird"),
    TETRIS("Tetris", "Games", "Open the installed block puzzle.", "tetris"),
    DOOM("DOOM", "Games", "Open the installed game on your Flipper.", "doom"),
    BARCODE("Barcode Generator", "Tools", "Display a barcode on the Flipper screen.", "barcode_app"),
    QR_CODE("QR Code", "Tools", "View QR codes saved on your SD card.", "qrcode"),
    GPS("GPS", "GPIO", "Read position from a connected NMEA module.", "gps_nmea", "GPIO/GPS/gps_nmea"),
    SIGNAL_GENERATOR("Signal Generator", "GPIO", "Open the GPIO test signal controls.", "signal_generator"),
    MUSIC_PLAYER("Music Player", "Media", "Open the music file picker.", "music_player"),
    VIDEO_PLAYER("Video Player", "Media", "Open the video file picker.", "video_player"),
    IR_REMOTE("IR Remote", "Infrared", "Open IR Remote or the bundled Infrared app.", null, "Infrared/infrared"),
    IR_SCOPE("IR Scope", "Infrared", "View incoming infrared pulses.", "ir_scope"),
    SPECTRUM_ANALYZER("Spectrum Analyzer", "Sub-GHz", "View signal levels across frequencies.", "spectrum_analyzer"),
    WEATHER_STATION("Weather Station", "Sub-GHz", "Read nearby compatible weather sensors.", "weather_station"),
    CLOCK("Clock", "Tools", "Show a clock face on the Flipper screen.", "clock", "Tools/nightstand"),
    DICE("Dice", "Games", "Open Dice D&D or Multi-Dice.", "dice_app", "Games/multi_dice");

    val lab: String? = alias?.let { "https://lab.flipper.net/apps/$it" }
    override val variants: Int get() = if (alternate == null) 1 else 2

    override fun path(variant: Int): String {
        require(variant in 0 until variants)
        val stem = if (variant == 0) "$category/${alias ?: "ir_remote"}" else requireNotNull(alternate)
        return "/ext/apps/$stem.fap"
    }
}

internal fun catalogCommand(text: String): CatalogApp? {
    val command = normalizedCommand(text)
    val verb = command.substringBefore(' ')
    if (verb != "open" && verb != "launch") return null
    val title = command.substringAfter(' ', "")
    return CatalogApp.entries.firstOrNull { it.title.equals(title, ignoreCase = true) }
}
