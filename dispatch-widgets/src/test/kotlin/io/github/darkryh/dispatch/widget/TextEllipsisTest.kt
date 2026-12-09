package io.github.darkryh.dispatch.widget

import com.github.ajalt.mordant.rendering.AnsiLevel
import com.github.ajalt.mordant.rendering.TextAlign
import com.github.ajalt.mordant.rendering.TextColors
import com.github.ajalt.mordant.terminal.Terminal
import io.github.darkryh.dispatch.constraints.Constraints
import io.github.darkryh.dispatch.modifier.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextEllipsisTest {
    private val escape = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")

    private fun visible(line: String): String = line.replace(escape, "")

    private fun ellipsized(
        text: String,
        maxWidth: Int,
        style: TextColors? = TextColors.gray,
    ) = TextMeasurable(
        text = text,
        modifier = Modifier,
        style = style,
        align = TextAlign.LEFT,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        markdown = false,
        terminal = Terminal(ansiLevel = AnsiLevel.TRUECOLOR, width = 80, height = 10, interactive = false),
    ).measure(Constraints(maxWidth = maxWidth, maxHeight = 10))

    @Test
    fun `styled text cut by maxLines keeps its escape sequences whole`() {
        val placeable = ellipsized("Discovered repositories, services, components, and validators", maxWidth = 36)

        val line = placeable.lines.single()
        val shown = visible(line)
        assertTrue(shown.endsWith("..."), "ends with an ellipsis: <$shown>")
        assertFalse("[" in shown || "\u001B" in shown, "no broken escape sequence on screen: <$shown>")
        assertFalse(shown.endsWith("0m") || "0m " in shown, "no reset fragment on screen: <$shown>")
        assertTrue(shown.length <= 36, "fits the measured width (${shown.length} > 36): <$shown>")
        assertTrue(line.endsWith("\u001B[39m") || line.endsWith("\u001B[0m"), "the style is still reset: ${line.takeLast(12)}")
    }

    @Test
    fun `plain text cut by maxLines still ends with an ellipsis`() {
        val placeable = ellipsized("hello wonderful world", maxWidth = 10, style = null)

        assertEquals(1, placeable.lines.size)
        assertTrue(placeable.lines.single().endsWith("..."))
        assertTrue(placeable.lines.single().length <= 10)
    }

    @Test
    fun `ellipsis replaces the last three visible characters and keeps every escape`() {
        val line = "\u001B[90mabcdefgh\u001B[39m"

        assertEquals("\u001B[90mabcde...\u001B[39m", ellipsizeStyledLine(line))
    }

    @Test
    fun `ellipsis keeps the width of a line whose styling changes mid-line`() {
        val line = "\u001B[1mab\u001B[22m\u001B[32mcdef\u001B[39m"

        val result = ellipsizeStyledLine(line)

        assertEquals("abc...", visible(result))
        assertEquals(6, visible(result).length)
        assertTrue(result.endsWith("\u001B[39m"))
    }

    @Test
    fun `short lines become a bare ellipsis`() {
        assertEquals("...", ellipsizeStyledLine("\u001B[90mab\u001B[39m"))
        assertEquals("...", ellipsizeStyledLine("abc"))
    }

    @Test
    fun `surrogate pairs count as one visible character`() {
        assertEquals("😀bc...", ellipsizeStyledLine("😀bcdef"))
    }

    @Test
    fun `hyperlinks survive the cut`() {
        val link = "\u001B]8;;https://example.com\u0007"
        val close = "\u001B]8;;\u0007"

        assertEquals("${link}abc...$close", ellipsizeStyledLine("${link}abcdef$close"))
    }
}
