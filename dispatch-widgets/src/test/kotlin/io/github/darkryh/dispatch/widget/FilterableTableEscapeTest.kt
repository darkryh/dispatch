package io.github.darkryh.dispatch.widget

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.github.ajalt.mordant.input.KeyboardEvent
import com.github.ajalt.mordant.input.MouseEvent
import com.github.ajalt.mordant.rendering.AnsiLevel
import com.github.ajalt.mordant.terminal.Terminal
import io.github.darkryh.dispatch.constraints.Constraints
import io.github.darkryh.dispatch.runtime.Composer
import io.github.darkryh.dispatch.runtime.DispatchConfig
import io.github.darkryh.dispatch.runtime.DispatchScope
import io.github.darkryh.dispatch.runtime.FocusRegistry
import io.github.darkryh.dispatch.runtime.KeyboardInterceptor
import io.github.darkryh.dispatch.runtime.LocalDispatchScope
import io.github.darkryh.dispatch.runtime.LocalFocusRegistry
import io.github.darkryh.dispatch.runtime.LocalKeyboardInterceptor
import io.github.darkryh.dispatch.runtime.LocalTerminal
import io.github.darkryh.dispatch.runtime.LocalTerminalHeight
import io.github.darkryh.dispatch.runtime.LocalTerminalWidth
import io.github.darkryh.dispatch.runtime.LocalTheme
import io.github.darkryh.dispatch.runtime.withComposer
import io.github.darkryh.dispatch.theme.DispatchTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Escape in a filtered table clears the filter before it exits, unless the caller opts out. */
class FilterableTableEscapeTest {
    private val rows = listOf("alpha", "beta", "gamma")

    private class Harness(
        content: Harness.() -> @Composable () -> Unit,
    ) {
        private val terminal = Terminal(ansiLevel = AnsiLevel.NONE, width = 60, height = 20, interactive = false)
        private val interceptor = KeyboardInterceptor()
        private val composer = Composer()
        private val scope =
            object : DispatchScope {
                override val terminal: Terminal = this@Harness.terminal
                override val theme: DispatchTheme = DispatchTheme.Dark
                override val args: Array<String> = emptyArray()
                override val terminalWidth: Int = 60
                override val terminalHeight: Int = 20

                override fun config(block: DispatchConfig.() -> Unit) = Unit

                override fun exit(code: Int) = Unit

                override fun hasFlag(name: String) = false

                override fun getArgument(name: String): String? = null

                override fun launch(block: suspend CoroutineScope.() -> Unit): Job = Job()

                override fun clearScreen(clearScrollback: Boolean) = Unit

                override fun onKeyEvent(handler: (KeyboardEvent) -> Unit) = Unit

                override fun onMouseEvent(handler: (MouseEvent) -> Unit) = Unit

                override fun content(block: @Composable () -> Unit) = Unit
            }
        private val body = content()

        fun render(): List<String> {
            withComposer(composer) {
                composer.startComposition()
                CompositionLocalProvider(
                    LocalTerminal provides terminal,
                    LocalTerminalWidth provides 60,
                    LocalTerminalHeight provides 20,
                    LocalKeyboardInterceptor provides interceptor,
                    LocalFocusRegistry provides FocusRegistry(),
                    LocalDispatchScope provides scope,
                    LocalTheme provides DispatchTheme.Dark,
                ) { body() }
                composer.endComposition()
            }
            return composer
                .getRootNode()
                ?.measure(Constraints.fixedWidth(60))
                ?.lines
                .orEmpty()
                .map { it.trimEnd() }
        }

        fun press(key: String) {
            interceptor.tryIntercept(KeyboardEvent(key))
            render()
        }
    }

    @Test
    fun `Escape clears a typed filter first, then exits`() {
        val state = FilterableTableState<String>()
        var exits = 0
        val harness =
            Harness {
                {
                    FilterableTable(
                        items = rows,
                        columns = listOf(TableColumn("Name") { it }),
                        onRowSelected = {},
                        onExit = { exits++ },
                        state = state,
                    )
                }
            }
        harness.render()
        harness.press("g")
        assertEquals("g", state.filterText)
        assertEquals(listOf("gamma"), state.filteredItems)

        harness.press("Escape")
        assertEquals("", state.filterText, "the first Escape clears the filter")
        assertEquals(0, exits, "and does not exit")
        assertEquals(rows, state.filteredItems)

        harness.press("Escape")
        assertEquals(1, exits, "Escape on an empty filter exits")
    }

    @Test
    fun `TableEscapeBehavior Exit keeps the previous behaviour`() {
        val state = FilterableTableState<String>()
        var exits = 0
        val harness =
            Harness {
                {
                    FilterableTable(
                        items = rows,
                        columns = listOf(TableColumn("Name") { it }),
                        onRowSelected = {},
                        onExit = { exits++ },
                        state = state,
                        escapeBehavior = TableEscapeBehavior.Exit,
                    )
                }
            }
        harness.render()
        harness.press("b")
        harness.press("Escape")
        assertEquals(1, exits)
        assertEquals("b", state.filterText)
    }

    @Test
    fun `clearFilter is available to callers and resets the selection`() {
        val state = FilterableTableState<String>()
        val harness =
            Harness {
                {
                    FilterableTable(
                        items = rows,
                        columns = listOf(TableColumn("Name") { it }),
                        onRowSelected = {},
                        onExit = {},
                        state = state,
                    )
                }
            }
        harness.render()
        harness.press("a")
        harness.press("ArrowDown")
        assertTrue(state.selectedIndex > 0)

        state.clearFilter()
        harness.render()
        assertEquals("", state.filterText)
        assertEquals(0, state.selectedIndex)
        assertEquals(rows, state.filteredItems)
    }
}
