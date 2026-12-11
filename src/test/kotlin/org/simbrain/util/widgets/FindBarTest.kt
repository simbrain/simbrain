package org.simbrain.util.widgets

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.JTextPane
import javax.swing.SwingUtilities
import javax.swing.text.DefaultHighlighter

class FindBarTest {

    private fun <T> onEdt(block: () -> T): T {
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** Lets a search that a change to the text asked for run. */
    private fun awaitRefresh() = SwingUtilities.invokeAndWait {}

    private fun FindBar.find(term: String) = onEdt {
        open()
        field.text = term
    }

    private val FindBar.count: String get() = onEdt { countLabel.text }

    @Test
    fun `the bar is hidden until opened and hidden again when closed`() {
        val bar = onEdt { FindBar(JTextPane()) }
        assertFalse(bar.isOpen)
        onEdt { bar.open() }
        assertTrue(bar.isOpen)
        onEdt { bar.close() }
        assertFalse(bar.isOpen)
    }

    @Test
    fun `every match is highlighted and counted, ignoring case, with the first one current`() {
        val pane = onEdt { JTextPane().apply { text = "One two one TWO one" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("one")
        assertEquals("1 / 3", bar.count)
        assertEquals(listOf(0..2, 8..10, 16..18), bar.matches)
        assertEquals(3, onEdt { pane.highlighter.highlights.size })
    }

    @Test
    fun `match case leaves out matches in another case`() {
        val pane = onEdt { JTextPane().apply { text = "One two one TWO one" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("one")
        onEdt { bar.matchCaseToggle.doClick() }
        assertEquals("1 / 2", bar.count)
        assertEquals(listOf(8..10, 16..18), bar.matches)
    }

    @Test
    fun `a term that isn't there says so, and an empty one says nothing`() {
        val pane = onEdt { JTextPane().apply { text = "one two" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("three")
        assertEquals("No results", bar.count)
        bar.find("")
        assertEquals("", bar.count)
        assertEquals(0, onEdt { pane.highlighter.highlights.size })
    }

    @Test
    fun `next and previous go around the matches and put the caret on the current one`() {
        val pane = onEdt { JTextPane().apply { text = "one two one two one" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("one")
        onEdt { bar.selectNext() }
        assertEquals("2 / 3", bar.count)
        assertEquals(8, onEdt { pane.caretPosition })
        onEdt { bar.selectNext() }
        onEdt { bar.selectNext() }
        assertEquals("1 / 3", bar.count)
        onEdt { bar.selectPrevious() }
        assertEquals("3 / 3", bar.count)
        assertEquals(16, onEdt { pane.caretPosition })
        assertEquals(3, onEdt { pane.highlighter.highlights.size })
    }

    @Test
    fun `text added around the current match keeps it current and leaves the caret alone`() {
        val pane = onEdt { JTextPane().apply { text = "one two one" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("one")
        onEdt { bar.selectNext() }
        onEdt {
            pane.caretPosition = pane.document.length
            pane.document.insertString(0, "one zero ", null)
            pane.document.insertString(pane.document.length, " one", null)
            bar.refresh()
        }
        awaitRefresh()
        assertEquals("3 / 4", bar.count)
        assertEquals(17, bar.matches[bar.currentIndex].first)
        assertEquals(onEdt { pane.document.length }, onEdt { pane.caretPosition })
    }

    @Test
    fun `next right after the text changed goes by where the matches are now`() {
        val pane = onEdt { JTextPane().apply { text = "one two one" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("one")
        onEdt {
            pane.document.insertString(0, "zero ", null)
            bar.refresh()
            bar.selectNext()
        }
        assertEquals("2 / 2", bar.count)
        assertEquals(13, onEdt { pane.caretPosition })
    }

    @Test
    fun `replaced text is searched from the start`() {
        val pane = onEdt { JTextPane().apply { text = "one two one" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("one")
        onEdt { bar.selectNext() }
        onEdt {
            pane.text = "three one"
            bar.refresh(keepCurrent = false)
        }
        awaitRefresh()
        assertEquals("1 / 1", bar.count)
        assertEquals(6, onEdt { pane.caretPosition })
    }

    @Test
    fun `text past what the bar is given to search isn't matched`() {
        val pane = onEdt { JTextPane().apply { text = "one two one" } }
        val bar = onEdt { FindBar(pane) { pane.document.getText(0, 7) } }
        bar.find("one")
        assertEquals("1 / 1", bar.count)
    }

    @Test
    fun `closing removes the bar's highlights and no others`() {
        val pane = onEdt { JTextPane().apply { text = "one two one" } }
        val bar = onEdt { FindBar(pane) }
        val other = onEdt { pane.highlighter.addHighlight(4, 7, DefaultHighlighter.DefaultPainter) }
        bar.find("one")
        assertEquals(3, onEdt { pane.highlighter.highlights.size })
        onEdt { bar.close() }
        assertEquals(listOf(other), onEdt { pane.highlighter.highlights.toList() })
    }

    @Test
    fun `a new highlighter on the text, as a change of theme gives it, gets the highlights`() {
        val pane = onEdt { JTextPane().apply { text = "one two one" } }
        val bar = onEdt { FindBar(pane) }
        bar.find("one")
        onEdt { bar.selectNext() }
        onEdt { pane.updateUI() }
        awaitRefresh()
        assertEquals(2, onEdt { pane.highlighter.highlights.size })
        assertEquals("2 / 2", bar.count)
    }

    @Test
    fun `a bar opens with the term and case setting in its memory`() {
        val memory = FindBar.Memory()
        val first = onEdt { FindBar(JTextPane().apply { text = "one One" }, memory) }
        first.find("One")
        onEdt { first.matchCaseToggle.doClick() }
        val second = onEdt { FindBar(JTextPane().apply { text = "One one One" }, memory) }
        onEdt { second.open() }
        assertEquals("One", onEdt { second.field.text })
        assertEquals("1 / 2", second.count)
    }
}
