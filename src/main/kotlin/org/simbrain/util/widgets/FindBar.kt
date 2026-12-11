/**
 * A browser-style find bar over a text component: a field, previous and next buttons, a match count, a match-case
 * toggle and a close button. Every match is highlighted, and the current one stands out, is scrolled into view and
 * takes the caret. The host adds the bar to its layout, where it takes no room until [FindBar.open] shows it, and calls
 * [FindBar.refresh] when the text it searches changes.
 */
package org.simbrain.util.widgets

import org.simbrain.util.ThemeColor
import java.awt.Color
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.BadLocationException
import javax.swing.text.DefaultHighlighter
import javax.swing.text.JTextComponent
import javax.swing.text.Position

private val allMatchColor = ThemeColor(Color(255, 230, 90), Color(120, 100, 20), useManualDark = true)
private val currentMatchColor = ThemeColor(Color(255, 150, 50), Color(160, 80, 20), useManualDark = true)

/**
 * @param memory the term and case setting the bar opens with
 * @param searchedText the text to search, which is the document's text or the start of it
 */
class FindBar(
    private val textComponent: JTextComponent,
    private val memory: Memory = Memory(),
    private val searchedText: () -> String = { textComponent.document.let { it.getText(0, it.length) } }
) : JPanel() {

    /** What a find bar opens with. Bars given the same one share it. */
    class Memory {
        var term = ""
        var matchCase = false
    }

    internal val field = JTextField(16)
    private val previousButton = JButton("‹").apply { toolTipText = "Previous match (Shift+Enter)" }
    private val nextButton = JButton("›").apply { toolTipText = "Next match (Enter)" }
    internal val countLabel = JLabel()
    internal val matchCaseToggle = JToggleButton("Aa").apply { toolTipText = "Match case" }
    private val closeButton = JButton("✕").apply { toolTipText = "Close (Esc)" }

    private val allMatchPainter = MatchPainter(allMatchColor)
    private val currentMatchPainter = MatchPainter(currentMatchColor)

    internal var matches: List<IntRange> = emptyList()
        private set

    /** The highlight of each match, in the same order. */
    private var highlights: MutableList<Any?> = mutableListOf()

    internal var currentIndex = -1
        private set

    /** Where the current match starts, which follows it as the text around it changes. */
    private var currentStart: Position? = null

    private var settingField = false

    private var refreshPending = false

    private var refreshKeepsCurrent = true

    val isOpen: Boolean get() = isVisible

    init {
        layout = BoxLayout(this, BoxLayout.X_AXIS)
        border = BorderFactory.createEmptyBorder(4, 6, 4, 6)
        isVisible = false
        add(JLabel("Find: "))
        add(field)
        add(Box.createHorizontalStrut(4))
        add(previousButton)
        add(nextButton)
        add(Box.createHorizontalStrut(8))
        add(countLabel)
        add(Box.createHorizontalStrut(8))
        add(matchCaseToggle)
        add(Box.createHorizontalStrut(4))
        add(closeButton)

        val fieldHeight = field.preferredSize.height
        field.minimumSize = Dimension(40, fieldHeight)
        field.maximumSize = Dimension(Int.MAX_VALUE, fieldHeight)
        countLabel.preferredSize = Dimension(64, fieldHeight)
        countLabel.minimumSize = Dimension(0, fieldHeight)
        countLabel.maximumSize = Dimension(64, fieldHeight)

        field.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = onFieldChanged()
            override fun removeUpdate(e: DocumentEvent?) = onFieldChanged()
            override fun changedUpdate(e: DocumentEvent?) = onFieldChanged()
        })

        previousButton.addActionListener { selectPrevious() }
        nextButton.addActionListener { selectNext() }
        closeButton.addActionListener { close() }
        matchCaseToggle.addActionListener {
            memory.matchCase = matchCaseToggle.isSelected
            runSearch(Anchor.CURRENT, reveal = true)
            field.requestFocusInWindow()
        }

        // A change of theme gives the text a new highlighter, which has none of the highlights
        textComponent.addPropertyChangeListener("highlighter") { refresh() }

        // On the bar rather than the field, so that they also work when one of its buttons has the focus
        bindKey(this, KeyEvent.VK_ENTER, 0) { selectNext() }
        bindKey(this, KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK) { selectPrevious() }
        bindKey(this, KeyEvent.VK_ESCAPE, 0) { close() }
    }

    /** Make Cmd+F, or Ctrl+F off the Mac, open the bar when the focus is anywhere in [host]. */
    fun bindOpenShortcut(host: JComponent) {
        val menuMask = if (GraphicsEnvironment.isHeadless()) {
            InputEvent.CTRL_DOWN_MASK
        } else {
            Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx
        }
        bindKey(host, KeyEvent.VK_F, menuMask) { open() }
    }

    /** Show the bar with the remembered term, go to the first match in view or after it, and take the focus. */
    fun open() {
        if (!isVisible) {
            isVisible = true
            parent?.revalidate()
        }
        settingField = true
        field.text = memory.term
        matchCaseToggle.isSelected = memory.matchCase
        settingField = false
        runSearch(Anchor.VIEWPORT, reveal = true)
        SwingUtilities.invokeLater {
            field.requestFocusInWindow()
            field.selectAll()
        }
    }

    /** Hide the bar, remove its highlights, and give the focus back to the text. */
    fun close() {
        if (isVisible) {
            isVisible = false
            parent?.revalidate()
        }
        clearMatches()
        textComponent.requestFocusInWindow()
    }

    /**
     * Search again after the text changed, soon rather than now, so that many changes in a row cost one search. Does
     * nothing while the bar is closed.
     *
     * @param keepCurrent true to stay on the match that was current, without scrolling or moving the caret, as when
     * text is added. False to go to the first match in view or after it, as when all of the text is replaced.
     */
    fun refresh(keepCurrent: Boolean = true) {
        if (!isVisible) return
        refreshKeepsCurrent = refreshKeepsCurrent && keepCurrent
        if (refreshPending) return
        refreshPending = true
        SwingUtilities.invokeLater { refreshNow() }
    }

    private fun refreshNow() {
        if (!refreshPending) return
        refreshPending = false
        val keepCurrent = refreshKeepsCurrent
        refreshKeepsCurrent = true
        if (!isVisible) return
        if (keepCurrent) runSearch(Anchor.CURRENT, reveal = false) else runSearch(Anchor.VIEWPORT, reveal = true)
    }

    fun selectNext() = step(1)

    fun selectPrevious() = step(-1)

    private fun onFieldChanged() {
        if (settingField) return
        memory.term = field.text
        runSearch(Anchor.CURRENT, reveal = true)
    }

    /** Where a search looks for the match to make current: from the top of what is in view, or from the last one. */
    private enum class Anchor { VIEWPORT, CURRENT }

    private fun runSearch(anchor: Anchor, reveal: Boolean) {
        refreshPending = false
        refreshKeepsCurrent = true
        val from = when (anchor) {
            Anchor.VIEWPORT -> firstVisibleOffset()
            Anchor.CURRENT -> currentStart?.offset ?: firstVisibleOffset()
        }
        clearMatches()
        matches = findMatches(field.text)
        highlights = matches.mapTo(ArrayList(matches.size)) { highlight(it, allMatchPainter) }
        if (matches.isNotEmpty()) {
            makeCurrent(matches.indexOfFirst { it.first >= from }.coerceAtLeast(0))
            if (reveal) revealCurrent()
        }
        updateStatus()
    }

    private fun findMatches(term: String): List<IntRange> {
        if (term.isEmpty()) return emptyList()
        val content = searchedText()
        val ignoreCase = !matchCaseToggle.isSelected
        val result = ArrayList<IntRange>()
        var i = content.indexOf(term, 0, ignoreCase)
        while (i >= 0) {
            result.add(i until i + term.length)
            i = content.indexOf(term, i + term.length, ignoreCase)
        }
        return result
    }

    private fun step(by: Int) {
        // The offsets of the matches are out of date until a pending search has run
        refreshNow()
        if (matches.isEmpty()) return
        val previous = currentIndex
        if (previous >= 0) rehighlight(previous, allMatchPainter)
        makeCurrent((previous + by).mod(matches.size))
        revealCurrent()
        updateStatus()
    }

    private fun makeCurrent(index: Int) {
        currentIndex = index
        rehighlight(index, currentMatchPainter)
        currentStart = try {
            textComponent.document.createPosition(matches[index].first)
        } catch (e: BadLocationException) {
            null
        }
    }

    private fun highlight(range: IntRange, painter: MatchPainter): Any? = try {
        textComponent.highlighter.addHighlight(range.first, range.last + 1, painter)
    } catch (e: BadLocationException) {
        null
    }

    private fun rehighlight(index: Int, painter: MatchPainter) {
        highlights[index]?.let(textComponent.highlighter::removeHighlight)
        highlights[index] = highlight(matches[index], painter)
    }

    private fun clearMatches() {
        highlights.filterNotNull().forEach(textComponent.highlighter::removeHighlight)
        highlights = mutableListOf()
        matches = emptyList()
        currentIndex = -1
        currentStart = null
    }

    /** Put the caret on the current match and scroll it into view, with some room above and below. */
    private fun revealCurrent() {
        val start = matches.getOrNull(currentIndex)?.first ?: return
        textComponent.caretPosition = start
        SwingUtilities.invokeLater {
            try {
                val bounds = textComponent.modelToView2D(start)?.bounds ?: return@invokeLater
                textComponent.scrollRectToVisible(Rectangle(bounds.x, bounds.y - 24, bounds.width, bounds.height + 48))
            } catch (e: BadLocationException) {
                // The text changed since, and the search that follows a change finds the match again
            }
        }
    }

    private fun firstVisibleOffset(): Int = textComponent.viewToModel2D(textComponent.visibleRect.location).coerceAtLeast(0)

    private fun updateStatus() {
        countLabel.text = when {
            field.text.isEmpty() -> ""
            matches.isEmpty() -> "No results"
            else -> "${currentIndex + 1} / ${matches.size}"
        }
        previousButton.isEnabled = matches.isNotEmpty()
        nextButton.isEnabled = matches.isNotEmpty()
    }

    private fun bindKey(component: JComponent, keyCode: Int, modifiers: Int, action: () -> Unit) {
        val name = "find-bar-$keyCode-$modifiers"
        component.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(keyCode, modifiers), name)
        component.actionMap.put(name, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = action()
        })
    }

    /** Paints in the color for the theme in use at the time, so that highlights follow a change of theme. */
    private class MatchPainter(private val themeColor: ThemeColor) : DefaultHighlighter.DefaultHighlightPainter(null) {
        override fun getColor(): Color = themeColor.resolved
    }
}
