package dev.dorsal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp

private val headingPattern = Regex("""^#{1,6}\s+(.*?)\s*#*\s*$""")
private val rulePattern = Regex("""^\s*(?:---+|\*\*\*+|___+)\s*$""")
private val bulletPattern = Regex("""^(\s*)[-*+]\s+(.*)$""")
private val numberedPattern = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
private val taskPattern = Regex("""^\[([ xX])]\s+(.*)$""")

/** Render the small, safe Markdown subset used by model replies. Links are labels, never auto-opened. */
internal fun markdownAnnotated(
    source: String,
    codeBackground: Color = Color.Unspecified,
    codeColor: Color = Color.Unspecified,
    linkColor: Color = Color.Unspecified,
    quoteColor: Color = Color.Unspecified
): AnnotatedString {
    val out = AnnotatedString.Builder()
    val lines = source.replace("\r\n", "\n").replace('\r', '\n').lines()
    var wrote = false
    fun gap() {
        if (wrote) out.append('\n')
        wrote = true
    }
    fun inline(text: String) {
        appendInline(out, text, codeBackground, codeColor, linkColor)
    }
    var i = 0
    while (i < lines.size) {
        val raw = lines[i]
        val trimmed = raw.trimStart()
        if (trimmed.startsWith("```")) {
            i++
            val code = mutableListOf<String>()
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                code += lines[i]
                i++
            }
            if (i < lines.size) i++
            for (line in code) {
                gap()
                out.withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    color = codeColor, background = codeBackground)) {
                    out.append(line)
                }
            }
            continue
        }
        gap()
        val heading = headingPattern.matchEntire(trimmed)
        when {
            heading != null -> {
                val level = trimmed.takeWhile { it == '#' }.length
                out.withStyle(SpanStyle(fontWeight = FontWeight.Bold,
                    fontSize = if (level == 1) 19.sp else if (level == 2) 17.sp else 16.sp)) {
                    inline(heading.groupValues[1])
                }
            }
            rulePattern.matches(raw) -> out.withStyle(SpanStyle(color = quoteColor)) {
                out.append("────────────")
            }
            trimmed.startsWith(">") -> {
                val body = trimmed.removePrefix(">").removePrefix(" ")
                out.withStyle(SpanStyle(color = quoteColor, fontStyle = FontStyle.Italic)) {
                    out.append("│ ")
                    inline(body)
                }
            }
            else -> {
                val bullet = bulletPattern.matchEntire(raw)
                val numbered = numberedPattern.matchEntire(raw)
                when {
                    bullet != null -> {
                        val rest = bullet.groupValues[2]
                        val task = taskPattern.matchEntire(rest)
                        out.append(bullet.groupValues[1])
                        if (task != null) {
                            out.append(if (task.groupValues[1].lowercase() == "x") "☑ " else "☐ ")
                            inline(task.groupValues[2])
                        } else {
                            out.append("• ")
                            inline(rest)
                        }
                    }
                    numbered != null -> {
                        out.append(numbered.groupValues[1])
                        out.append(numbered.groupValues[2])
                        out.append(". ")
                        inline(numbered.groupValues[3])
                    }
                    else -> inline(raw)
                }
            }
        }
        i++
    }
    return out.toAnnotatedString()
}

private fun appendInline(
    out: AnnotatedString.Builder,
    text: String,
    codeBackground: Color,
    codeColor: Color,
    linkColor: Color
) {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '\\' && i + 1 < text.length) {
            out.append(text[i + 1])
            i += 2
            continue
        }
        if (c == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i) {
                out.withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    color = codeColor, background = codeBackground)) {
                    out.append(text.substring(i + 1, end))
                }
                i = end + 1
                continue
            }
        }
        if (c == '[') {
            val close = text.indexOf("](", i + 1)
            if (close > i) {
                val end = closingParen(text, close + 1)
                if (end > close) {
                    val label = text.substring(i + 1, close).ifBlank { text.substring(close + 2, end) }
                    out.withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                        appendInline(out, label, codeBackground, codeColor, linkColor)
                    }
                    i = end + 1
                    continue
                }
            }
        }
        if (c == '*' || c == '_' || c == '~') {
            val double = i + 1 < text.length && text[i + 1] == c
            if (c == '~' && !double) {
                out.append(c)
                i++
                continue
            }
            val marker = if (double) c.toString().repeat(2) else c.toString()
            val end = text.indexOf(marker, i + marker.length)
            if (end > i + marker.length) {
                val style = when {
                    c == '~' -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    double -> SpanStyle(fontWeight = FontWeight.Bold)
                    else -> SpanStyle(fontStyle = FontStyle.Italic)
                }
                out.withStyle(style) {
                    appendInline(out, text.substring(i + marker.length, end), codeBackground, codeColor, linkColor)
                }
                i = end + marker.length
                continue
            }
        }
        out.append(c)
        i++
    }
}

private fun closingParen(text: String, open: Int): Int {
    var depth = 0
    for (i in open until text.length) {
        if (text[i] == '(') depth++
        else if (text[i] == ')' && --depth == 0) return i
    }
    return -1
}
