package io.github.darkryh.dispatch.widget

import androidx.compose.runtime.Composable
import com.github.ajalt.mordant.markdown.Markdown
import com.github.ajalt.mordant.rendering.Lines
import com.github.ajalt.mordant.rendering.OverflowWrap
import com.github.ajalt.mordant.rendering.Span
import com.github.ajalt.mordant.rendering.TextAlign
import com.github.ajalt.mordant.rendering.TextStyle
import com.github.ajalt.mordant.rendering.Whitespace
import io.github.darkryh.dispatch.constraints.Constraints
import io.github.darkryh.dispatch.layout.Measurable
import io.github.darkryh.dispatch.layout.Placeable
import io.github.darkryh.dispatch.layout.SimplePlaceable
import io.github.darkryh.dispatch.modifier.Modifier
import io.github.darkryh.dispatch.modifier.applyToConstraints
import io.github.darkryh.dispatch.runtime.HibernationRegistry
import io.github.darkryh.dispatch.runtime.LocalTerminal
import io.github.darkryh.dispatch.runtime.composableWidget
import com.github.ajalt.mordant.rendering.Line as MordantLine
import com.github.ajalt.mordant.widgets.Text as MordantText

/**
 * Display styled text.
 *
 * Example:
 * ```kotlin
 * Text("Hello, World!")
 * Text("Bold text", style = TextStyle(bold = true))
 * Text("Long text that wraps", maxLines = 3, overflow = TextOverflow.Ellipsis)
 * ```
 *
 * @param text The text to display.
 * @param modifier Modifiers to apply.
 * @param style Text styling (bold, color, etc.).
 * @param align Text alignment within the available width.
 * @param maxLines Maximum number of lines (null for unlimited).
 * @param overflow How to handle text that exceeds maxLines.
 */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle? = null,
    align: TextAlign = TextAlign.LEFT,
    maxLines: Int? = null,
    overflow: TextOverflow = TextOverflow.Clip,
    markdown: Boolean = false,
) {
    val terminal = LocalTerminal.current
    composableWidget("Text") {
        TextMeasurable(
            text = text,
            modifier = modifier,
            style = style,
            align = align,
            maxLines = maxLines,
            overflow = overflow,
            markdown = markdown,
            terminal = terminal,
        )
    }
}

/**
 * How to handle text overflow.
 */
enum class TextOverflow {
    /**
     * Simply clip the text at the boundary.
     */
    Clip,

    /**
     * Add ellipsis (...) at the end of the last visible line.
     */
    Ellipsis,

    /**
     * Allow the text to overflow (visible beyond bounds).
     */
    Visible,
}

/**
 * Measurable implementation for Text.
 */
internal class TextMeasurable(
    private val text: String,
    override val modifier: Modifier,
    private val style: TextStyle?,
    private val align: TextAlign,
    private val maxLines: Int?,
    private val overflow: TextOverflow,
    private val markdown: Boolean,
    private val terminal: com.github.ajalt.mordant.terminal.Terminal,
) : Measurable {
    override fun measure(constraints: Constraints): Placeable {
        val modifiedConstraints = modifier.applyToConstraints(constraints)
        val maxWidth = modifiedConstraints.maxWidth.takeIf { it != Int.MAX_VALUE }

        // Mordant's `TextAlign.LEFT` pads the rendered line to the available width. In Dispatch, a Text
        // without an explicit width modifier should measure to its intrinsic width, so treat LEFT as
        // "no alignment / no padding".
        val effectiveAlign = if (align == TextAlign.LEFT) TextAlign.NONE else align

        // Use Mordant's renderer to handle wide/combining chars, wrapping, and alignment.
        val renderedWidth = maxWidth ?: 10_000
        val renderedLines =
            renderText(
                maxWidth = maxWidth,
                renderedWidth = renderedWidth,
                align = effectiveAlign,
            )
        val rendered = terminal.render(renderedLines)

        // The trim sentinel is only injected on the plain-text path, so the markdown path needs no
        // strip at all, and plain lines without the sentinel are returned untouched (no per-line
        // String allocation from replace()).
        val strippedLines =
            if (markdown) {
                rendered.lines()
            } else {
                rendered.lines().map { line ->
                    if (line.indexOf(TRIM_SENTINEL) >= 0) line.replace(TRIM_SENTINEL_STRING, "") else line
                }
            }

        val lines =
            strippedLines
                .let { list ->
                    val effectiveMaxLines = maxLines ?: modifiedConstraints.maxHeight.takeIf { it != Int.MAX_VALUE }
                    if (effectiveMaxLines != null && list.size > effectiveMaxLines) {
                        when (overflow) {
                            TextOverflow.Clip -> list.take(effectiveMaxLines)
                            TextOverflow.Ellipsis -> {
                                val truncated = list.take(effectiveMaxLines).toMutableList()
                                if (truncated.isNotEmpty()) {
                                    truncated[truncated.lastIndex] = ellipsizeStyledLine(truncated.last())
                                }
                                truncated
                            }
                            TextOverflow.Visible -> list
                        }
                    } else {
                        list
                    }
                }

        val width = modifiedConstraints.constrainWidth(renderedLines.width)
        val height = modifiedConstraints.constrainHeight(lines.size)

        return SimplePlaceable(
            width = width,
            height = height,
            lines = lines,
        )
    }

    private fun renderText(
        maxWidth: Int?,
        renderedWidth: Int,
        align: TextAlign,
    ): Lines {
        if (!markdown) {
            return renderPlainText(maxWidth = maxWidth, renderedWidth = renderedWidth, align = align)
        }

        // Memoize the parsed+rendered markdown. The output is a pure function of (terminal, text,
        // width, style): the terminal identity subsumes its capabilities (theme/ansi level/links),
        // which are fixed for a terminal's lifetime, so a cache hit can never serve bytes rendered
        // for a different terminal or width. Re-measures of unchanged markdown (relayout, scroll,
        // focus) skip the expensive AST parse entirely.
        val cacheKey = MarkdownCacheKey(terminal, text, renderedWidth, style)
        markdownLinesCache[cacheKey]?.let { return it }

        val markdownLines =
            try {
                Markdown(text).render(terminal, width = renderedWidth)
            } catch (_: Exception) {
                // Streaming LLM output can contain transient malformed markdown (e.g., unfinished fences).
                // Fall back to plain text so a parser failure can't crash the render loop.
                // The fallback is intentionally NOT cached.
                return renderPlainText(maxWidth = maxWidth, renderedWidth = renderedWidth, align = align)
            }

        val styled = style?.let { markdownLines.withBaseStyle(it) } ?: markdownLines
        markdownLinesCache[cacheKey] = styled
        return styled
    }

    private fun renderPlainText(
        maxWidth: Int?,
        renderedWidth: Int,
        align: TextAlign,
    ): Lines {
        val styledText = style?.invoke(text) ?: text
        val renderedText =
            styledText
                // Whitespace.PRE_WRAP trims whitespace at EOL; preserve trailing spaces by ensuring a
                // non-whitespace, zero-width sentinel is present at each explicit line end.
                .replace("\n", "$TRIM_SENTINEL\n") + TRIM_SENTINEL

        return MordantText(
            renderedText,
            whitespace = Whitespace.PRE_WRAP,
            align = align,
            overflowWrap = OverflowWrap.NORMAL,
            width = maxWidth,
        ).render(terminal, width = renderedWidth)
    }

    private data class MarkdownCacheKey(
        val terminal: com.github.ajalt.mordant.terminal.Terminal,
        val text: String,
        val width: Int,
        val style: TextStyle?,
    )

    private companion object {
        private const val MARKDOWN_CACHE_MAX = 128

        /**
         * Shared, bounded, access-ordered LRU of rendered markdown lines. Synchronized because the
         * frame/render loop may measure from more than one thread over the app's lifetime.
         */
        private val markdownLinesCache: MutableMap<MarkdownCacheKey, Lines> =
            java.util.Collections.synchronizedMap(
                object : LinkedHashMap<MarkdownCacheKey, Lines>(64, 0.75f, true) {
                    override fun removeEldestEntry(eldest: Map.Entry<MarkdownCacheKey, Lines>): Boolean = size > MARKDOWN_CACHE_MAX
                },
            )

        init {
            // Process-global cache: register once and never unregister. On hibernation the runtime
            // clears it on the UI dispatcher, but other threads may still measure, so honour the
            // synchronizedMap contract by guarding the clear with the map's monitor.
            HibernationRegistry.registerReleaser {
                synchronized(markdownLinesCache) { markdownLinesCache.clear() }
            }
        }

        private const val TRIM_SENTINEL = '\u0000'

        private val TRIM_SENTINEL_STRING = TRIM_SENTINEL.toString()

        private fun Lines.withBaseStyle(style: TextStyle): Lines =
            Lines(
                lines.map { line ->
                    MordantLine(
                        spans = line.spans.map { span -> Span.word(span.text, style + span.style) },
                        endStyle = style + line.endStyle,
                    )
                },
            )
    }
}

/**
 * Ends a rendered line with `...` while keeping its visible width.
 *
 * The line already carries ANSI styling, so it is cut by visible characters: the last three
 * visible characters give way to the ellipsis, and every escape sequence is kept, including the
 * resets after the cut point. Cutting raw characters instead would split a reset such as
 * `ESC[0m`, leaving `0m` on screen and a line wider than the one measured.
 */
internal fun ellipsizeStyledLine(line: String): String {
    var visible = 0
    var index = 0
    while (index < line.length) {
        val skip = styledEscapeLength(line, index)
        if (skip > 0) {
            index += skip
        } else {
            visible++
            index += Character.charCount(line.codePointAt(index))
        }
    }
    if (visible <= ELLIPSIS.length) return ELLIPSIS

    val keep = visible - ELLIPSIS.length
    val out = StringBuilder(line.length)
    var kept = 0
    index = 0
    while (index < line.length) {
        val skip = styledEscapeLength(line, index)
        if (skip > 0) {
            out.append(line, index, index + skip)
            index += skip
            continue
        }
        val next = index + Character.charCount(line.codePointAt(index))
        if (kept < keep) {
            out.append(line, index, next)
            kept++
            if (kept == keep) out.append(ELLIPSIS)
        }
        index = next
    }
    return out.toString()
}

private const val ELLIPSIS = "..."

/** Length of the CSI, OSC or two-byte escape sequence starting at [start], or 0 when there is none. */
private fun styledEscapeLength(
    text: String,
    start: Int,
): Int {
    if (text[start] != '\u001B' || start + 1 >= text.length) return 0
    return when (text[start + 1]) {
        '[' -> {
            var i = start + 2
            while (i < text.length) {
                if (text[i] in '@'..'~') return i - start + 1
                i++
            }
            0
        }
        ']' -> {
            var i = start + 2
            while (i < text.length) {
                if (text[i] == '\u0007') return i - start + 1
                if (text[i] == '\u001B' && i + 1 < text.length && text[i + 1] == '\\') return i - start + 2
                i++
            }
            0
        }
        else -> 2
    }
}
