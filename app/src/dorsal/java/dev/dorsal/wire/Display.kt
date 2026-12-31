package dev.dorsal.wire

/** Local monochrome UI for the physical display. The phone never injects button events. */
object Display {
    const val WIDTH = 128
    const val HEIGHT = 64
    const val SIZE = WIDTH * HEIGHT / 8
    const val ROWS = 4
    const val CHARS = 20

    /** Blank agent mode: no controls or hints, just the centered Dorsal wordmark. */
    fun blank(): ByteArray {
        val page = Page(drawLines = false)
        page.text(46, 28, "Dorsal")
        return page.data
    }

    fun menu(items: List<String>, selected: Int, hint: String? = null): ByteArray {
        require(selected in items.indices) { "Pick an available device check" }
        val page = Page()
        page.brand()
        val count = "${selected + 1}/${items.size}".takeLast(9)
        page.text(WIDTH - 6 * count.length, 1, count)
        val first = (selected - 1).coerceIn(0, (items.size - ROWS).coerceAtLeast(0))
        for (row in 0 until minOf(ROWS, items.size)) {
            val index = first + row
            val top = 11 + row * 10
            if (index == selected) {
                page.bar(top)
                page.text(2, top + 1, ">", inverted = true)
            }
            page.text(8, top + 1, items[index], inverted = index == selected)
        }
        page.text(1, 55, hint ?: "↑↓ Move  OK Run  Back")
        return page.data
    }

    /** Up to four pre-formatted rows, with overflow indicated rather than silently clipped. */
    fun detail(title: String, lines: List<String>, paged: Boolean = false, hint: String? = null): ByteArray {
        val page = Page()
        page.text(4, 1, title)
        for (row in 0 until minOf(ROWS, lines.size)) {
            val text = if (row == ROWS - 1 && lines.size > ROWS) {
                lines[row].take(CHARS - 1) + "…"
            } else {
                lines[row]
            }
            page.text(4, 12 + row * 10, text)
        }
        page.text(1, 55, hint ?: if (paged) "↑↓ Page OK Run Back" else "OK Repeat   Back Menu")
        return page.data
    }

    fun taskMenu(title: String, choices: List<String>, selected: Int): ByteArray {
        require(title.trim().isNotEmpty() && title.length <= 20 && title.all { it in ' '..'~' })
        require(choices.size in 1..4 && selected in choices.indices)
        require(choices.all { it.trim().isNotEmpty() && it.length <= 20 && it.all { c -> c in ' '..'~' } })
        val page = Page()
        page.text(4, 1, title)
        for (row in choices.indices) {
            val top = 11 + row * 10
            if (row == selected) {
                page.bar(top)
                page.text(2, top + 1, ">", inverted = true)
            }
            page.text(8, top + 1, choices[row], inverted = row == selected)
        }
        page.text(1, 55, "↑↓ Pick  OK Go  Back")
        return page.data
    }

    fun taskMessage(title: String, lines: List<String>): ByteArray {
        require(title.trim().isNotEmpty() && title.length <= 20 && title.all { it in ' '..'~' })
        require(lines.size in 1..4 && lines.all { it.trim().isNotEmpty() && it.length <= 20 && it.all { c -> c in ' '..'~' } })
        val page = Page()
        page.text(4, 1, title)
        lines.forEachIndexed { row, line -> page.text(4, 12 + row * 10, line) }
        page.text(1, 55, "OK Next  Back Stop")
        return page.data
    }

    fun taskChecklist(title: String, steps: List<TaskStep>): ByteArray {
        require(title.trim().isNotEmpty() && title.length <= 20 && title.all { it in ' '..'~' })
        require(steps.size in 1..4)
        val page = Page()
        page.text(4, 1, title)
        steps.forEachIndexed { row, step ->
            val top = 11 + row * 10
            when (step.state) {
                TaskStepState.ACTIVE -> {
                    page.bar(top)
                    page.text(2, top + 1, ">", inverted = true)
                    page.text(12, top + 1, step.label, inverted = true)
                }
                TaskStepState.DONE -> {
                    page.checkMark(3, top + 2)
                    page.text(12, top + 1, step.label)
                }
                TaskStepState.PENDING -> {
                    page.hollowSquare(3, top + 3)
                    page.text(12, top + 1, step.label)
                }
            }
        }
        page.text(1, 55, "OK Next  Back Stop")
        return page.data
    }

    private class Page(drawLines: Boolean = true) {
        val data = ByteArray(SIZE)

        init {
            if (drawLines) {
                for (x in 0 until WIDTH) {
                    pixel(x, 9)
                    pixel(x, 52)
                }
            }
        }

        // The virtual-display renderer consumes row-major, LSB-first XBM, unlike screen streaming.
        private fun pixel(x: Int, y: Int, dark: Boolean = true) {
            val offset = y * (WIDTH / 8) + (x shr 3)
            val mask = 1 shl (x and 7)
            val value = data[offset].toInt()
            data[offset] = (if (dark) value or mask else value and mask.inv()).toByte()
        }

        fun bar(top: Int) {
            for (dy in 0..9) {
                val inset = if (dy == 0 || dy == 9) 1 else 0
                for (x in inset until WIDTH - inset) pixel(x, top + dy)
            }
        }

        fun brand() {
            // Pocket-sized face with a pair of antennae.
            pixel(3, 0)
            pixel(9, 0)
            for (x in 2..10) {
                val inset = if (x == 2 || x == 10) 1 else 0
                for (y in 1 + inset..7 - inset) pixel(x, y)
            }
            for (x in intArrayOf(4, 8)) {
                pixel(x, 3, false)
                pixel(x, 4, false)
            }
            text(14, 1, "Dorsal")
        }

        fun checkMark(left: Int, top: Int) {
            for (i in 0..2) pixel(left + i, top + i)
            for (i in 0..3) pixel(left + 2 + i, top + 2 - i)
        }

        fun hollowSquare(left: Int, top: Int) {
            for (i in 0..3) {
                pixel(left + i, top)
                pixel(left + i, top + 3)
                pixel(left, top + i)
                pixel(left + 3, top + i)
            }
        }

        fun text(left: Int, top: Int, text: String, inverted: Boolean = false) {
            val limit = (WIDTH - left + 1) / 6
            val line = if (text.length > limit) text.take(limit - 1) + "…" else text
            line.forEachIndexed { index, char ->
                val glyph = glyph(char)
                for (x in 0 until 5) {
                    val column = (glyph ushr (32 - x * 8)).toInt()
                    for (y in 0 until 7) {
                        if (column and (1 shl y) != 0) pixel(left + index * 6 + x, top + y, !inverted)
                    }
                }
            }
        }
    }

    // Five columns per glyph, top pixel in the low bit. No platform fonts or bitmap scaling.
    private fun glyph(c: Char): Long = when (c) {
        'A' -> 0x7e0909097e
        'B' -> 0x7f49494936
        'C' -> 0x3e41414122
        'D' -> 0x7f4141221c
        'E' -> 0x7f49494941
        'F' -> 0x7f09090901
        'G' -> 0x3e4141493a
        'H' -> 0x7f0808087f
        'I' -> 0x00417f4100
        'J' -> 0x2040413f01
        'K' -> 0x7f08142241
        'L' -> 0x7f40404040
        'M' -> 0x7f020c027f
        'N' -> 0x7f0408107f
        'O' -> 0x3e4141413e
        'P' -> 0x7f09090906
        'Q' -> 0x3e4151215e
        'R' -> 0x7f09192946
        'S' -> 0x2649494932
        'T' -> 0x01017f0101
        'U' -> 0x3f4040403f
        'V' -> 0x1f2040201f
        'W' -> 0x7f2010207f
        'X' -> 0x6314081463
        'Y' -> 0x0304780403
        'Z' -> 0x6151494543
        'a' -> 0x2054545478
        'b' -> 0x7f48444438
        'c' -> 0x3844444420
        'd' -> 0x384444487f
        'e' -> 0x3854545418
        'f' -> 0x087e090102
        'g' -> 0x0c5252523e
        'h' -> 0x7f08040478
        'i' -> 0x00447d4000
        'j' -> 0x2040443d00
        'k' -> 0x007f102844
        'l' -> 0x00417f4000
        'm' -> 0x7c04780478
        'n' -> 0x7c08040478
        'o' -> 0x3844444438
        'p' -> 0x7e1212120c
        'q' -> 0x0c1212147e
        'r' -> 0x7c08040408
        's' -> 0x4854545424
        't' -> 0x043f444020
        'u' -> 0x3c4040207c
        'v' -> 0x1c2040201c
        'w' -> 0x3c4030403c
        'x' -> 0x4428102844
        'y' -> 0x0e5050503e
        'z' -> 0x4464544c44
        '0' -> 0x3e5149453e
        '1' -> 0x00427f4000
        '2' -> 0x6251494946
        '3' -> 0x2241494936
        '4' -> 0x1814127f10
        '5' -> 0x2f49494931
        '6' -> 0x3e49494930
        '7' -> 0x0171090503
        '8' -> 0x3649494936
        '9' -> 0x064949493e
        ' ' -> 0
        '.' -> 0x0060600000
        ',' -> 0x0040200000
        ':' -> 0x0036360000
        '/' -> 0x6010080403
        '-', '−', '—', '–' -> 0x0808080808
        '_' -> 0x4040404040
        '+' -> 0x08083e0808
        '%' -> 0x2313086462
        '°' -> 0x0205020000
        '(' -> 0x001c224100
        ')' -> 0x0041221c00
        '>' -> 0x0041221408
        '<' -> 0x0814224100
        '↑' -> 0x04027f0204
        '↓' -> 0x10207f2010
        '…' -> 0x4000400040
        '·' -> 0x0008080000
        '!' -> 0x00005f0000
        else -> 0x0201590906
    }
}
