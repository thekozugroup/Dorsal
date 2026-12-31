package dev.dorsal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.*
import org.junit.Test

class MarkdownTest {
    @Test fun removesRawMarkersAndStylesCommonModelFormatting() {
        val source = """
            # Battery report

            Use **bold**, *italic*, ~~old~~ and `code`.

            - one
            - [x] done

            1. first
            2. second

            > Keep it short.

            ```kotlin
            val x = 1
            ```

            [Read more](https://example.test/help)
        """.trimIndent()
        val text = markdownAnnotated(source, Color(1), Color(2), Color(3), Color(4))
        val plain = text.text
        for (raw in listOf("# ", "**", "~~", "`", "```", "> ", "[Read more](")) {
            assertFalse("Raw $raw should not render", plain.contains(raw))
        }
        assertTrue(plain.startsWith("Battery report"))
        assertTrue(plain.contains("Use bold, italic, old and code."))
        assertTrue(plain.contains("• one"))
        assertTrue(plain.contains("☑ done"))
        assertTrue(plain.contains("1. first"))
        assertTrue(plain.contains("│ Keep it short."))
        assertTrue(plain.contains("val x = 1"))
        assertTrue(plain.contains("Read more"))
        assertTrue(text.spanStyles.any {
            it.item.fontWeight == FontWeight.Bold && plain.substring(it.start, it.end) == "Battery report"
        })
        assertTrue(text.spanStyles.any {
            it.item.fontWeight == FontWeight.Bold && plain.substring(it.start, it.end) == "bold"
        })
        assertTrue(text.spanStyles.any {
            it.item.fontStyle == FontStyle.Italic && plain.substring(it.start, it.end) == "italic"
        })
        assertTrue(text.spanStyles.any {
            it.item.textDecoration == TextDecoration.LineThrough && plain.substring(it.start, it.end) == "old"
        })
        assertTrue(text.spanStyles.any {
            it.item.fontFamily == FontFamily.Monospace && plain.substring(it.start, it.end) == "code"
        })
        assertTrue(text.spanStyles.any {
            it.item.textDecoration == TextDecoration.Underline && plain.substring(it.start, it.end) == "Read more"
        })
    }

    @Test fun leavesOrdinaryTextReadableAndDoesNotExecuteLinks() {
        val plain = "Battery 82%. Storage has 4 GB free.\n\nAsk again if needed."
        assertEquals(plain, markdownAnnotated(plain).text)
        val link = markdownAnnotated("[click](javascript:alert(1))")
        assertEquals("click", link.text)
        assertTrue(link.spanStyles.any { it.item.textDecoration == TextDecoration.Underline })
    }
}
