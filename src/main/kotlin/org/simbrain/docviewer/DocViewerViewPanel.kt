package org.simbrain.docviewer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.simbrain.util.CmdOrCtrl
import org.simbrain.util.KeyCombination
import org.simbrain.util.Shift
import org.simbrain.util.Theme
import org.simbrain.util.UiScope
import org.simbrain.util.htmlHex
import org.simbrain.util.onUi
import org.simbrain.util.widgets.CornerMenuPane
import org.simbrain.util.widgets.FindBar
import org.simbrain.workspace.gui.SimbrainDesktop
import java.awt.*
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.file.Paths
import javax.swing.*
import javax.swing.event.HyperlinkEvent
import javax.swing.text.html.HTMLDocument

/**
 * Renders documentation as html and provides a browser style inline find bar (Cmd/Ctrl+F) over the rendered text,
 * with next / previous navigation, a live match count, case sensitivity, scroll-to-match, and a remembered search term.
 * The bar is a [FindBar].
 *
 * The text can be made larger or smaller with Cmd/Ctrl and plus, minus or 0 while the focus is in the panel; see
 * [DocTextZoom]. A menu with these commands and Find opens from the ⋮ in the corner or with a right-click.
 *
 * Clicking a link scrolls to a heading, offers to open a simulation, or opens the system browser; see [DocLink].
 *
 * @param openSimulation called with the name in a clicked simulation link
 */
class DocViewerViewPanel(
    private val openSimulation: (String) -> Unit = { SimbrainDesktop.openLinkedSimulation(it) }
) : JPanel(BorderLayout()) {

    var text: String
        get() = renderedTextPanel.text
        set(value) {
            renderedTextPanel.text = value
            findBar.refresh(keepCurrent = false)
        }

    val renderedTextPanel = object : JEditorPane() {
        // A live theme switch calls updateUI, so the theme colors are re-applied here
        override fun updateUI() {
            super.updateUI()
            applyThemeStyles()
        }
    }.apply {
        contentType = "text/html"
        isEditable = false
        applyThemeStyles()
        applyFontSizes(DocViewerPreferences.textZoom)
        addHyperlinkListener { e ->
            if (e.eventType == HyperlinkEvent.EventType.ACTIVATED) {
                when (val link = DocLink.parse(e.description ?: "")) {
                    is DocLink.Anchor -> scrollToAnchor(link.id)
                    is DocLink.Simulation -> openSimulation(link.name)
                    is DocLink.External -> e.url?.let { browse(it) }
                }
            }
        }
    }

    private val findBar = FindBar(renderedTextPanel, findMemory)

    /** The zoom the text is currently drawn at. */
    private var shownZoom = DocViewerPreferences.textZoom

    private var viewScope: CoroutineScope? = null

    init {
        val scrollPane = JScrollPane(renderedTextPanel)
        add(CornerMenuPane(scrollPane, "Find and text size") { button ->
            // So that the keys shown in the menu work afterwards
            renderedTextPanel.requestFocusInWindow()
            val menu = createMenu()
            menu.show(button, button.width - menu.preferredSize.width, button.height)
        }, BorderLayout.CENTER)
        add(findBar, BorderLayout.NORTH)
        renderedTextPanel.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = showMenuIfAsked(e)
            override fun mouseReleased(e: MouseEvent) = showMenuIfAsked(e)
            private fun showMenuIfAsked(e: MouseEvent) {
                if (e.isPopupTrigger) createMenu().show(e.component, e.x, e.y)
            }
        })
        findBar.bindOpenShortcut(this)
        // Plus is Shift and equals on many keyboards, and a key of its own on others
        bindZoomKeys(
            "larger-text",
            CmdOrCtrl + KeyEvent.VK_EQUALS,
            CmdOrCtrl + KeyEvent.VK_EQUALS + Shift,
            CmdOrCtrl + KeyEvent.VK_PLUS,
            CmdOrCtrl + KeyEvent.VK_ADD
        ) { zoomIn() }
        bindZoomKeys("smaller-text", CmdOrCtrl + KeyEvent.VK_MINUS, CmdOrCtrl + KeyEvent.VK_SUBTRACT) { zoomOut() }
        bindZoomKeys("standard-text", CmdOrCtrl + KeyEvent.VK_0, CmdOrCtrl + KeyEvent.VK_NUMPAD0) { zoomToStandard() }
    }

    override fun addNotify() {
        super.addNotify()
        viewScope?.cancel()
        viewScope = UiScope().also { scope -> DocViewerPreferences.onUi(scope) { showZoom() } }
        showZoom()
    }

    override fun removeNotify() {
        viewScope?.cancel()
        viewScope = null
        super.removeNotify()
    }

    private fun zoomIn() = DocTextZoom.set(DocTextZoom.larger(DocViewerPreferences.textZoom))

    private fun zoomOut() = DocTextZoom.set(DocTextZoom.smaller(DocViewerPreferences.textZoom))

    private fun zoomToStandard() = DocTextZoom.set(DocTextZoom.STANDARD)

    /** Redraw the text at the current zoom, keeping the line at the top of the view where it is. */
    private fun showZoom() {
        val zoom = DocViewerPreferences.textZoom
        if (zoom == shownZoom) return
        shownZoom = zoom
        val pane = renderedTextPanel
        val atTop = pane.visibleRect.y <= 0
        val topOffset = pane.viewToModel2D(pane.visibleRect.location).coerceAtLeast(0)
        pane.applyFontSizes(zoom)
        // Laid out text keeps its old fonts until its views are rebuilt, which a change of document does
        val document = pane.document
        pane.document = pane.editorKit.createDefaultDocument()
        pane.document = document
        pane.caretPosition = topOffset.coerceAtMost(document.length)
        // After the scrolling that moving the caret asks for
        SwingUtilities.invokeLater {
            validate()
            if (atTop) pane.scrollRectToVisible(Rectangle(0, 0, 1, 1)) else scrollToOffset(topOffset)
        }
    }

    private fun createMenu() = JPopupMenu().apply {
        fun item(label: String, shortcut: KeyCombination, enabled: Boolean = true, action: () -> Unit) {
            add(JMenuItem(label).apply {
                shortcut.withKeyStroke { accelerator = it }
                isEnabled = enabled
                addActionListener { action() }
            })
        }
        val zoom = DocViewerPreferences.textZoom
        item("Find...", CmdOrCtrl + KeyEvent.VK_F) { findBar.open() }
        addSeparator()
        item("Larger text", CmdOrCtrl + KeyEvent.VK_PLUS, zoom < DocTextZoom.levels.last()) { zoomIn() }
        item("Smaller text", CmdOrCtrl + KeyEvent.VK_MINUS, zoom > DocTextZoom.levels.first()) { zoomOut() }
        item("Standard size", CmdOrCtrl + KeyEvent.VK_0, zoom != DocTextZoom.STANDARD) { zoomToStandard() }
    }

    private fun bindZoomKeys(name: String, vararg keys: KeyCombination, action: () -> Unit) {
        keys.forEach { key ->
            key.withKeyStroke { getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(it, name) }
        }
        actionMap.put(name, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = action()
        })
    }

    /** Scroll so that the element with this id, or the html anchor with this name, is at the top of the view. */
    private fun scrollToAnchor(id: String) {
        val element = (renderedTextPanel.document as? HTMLDocument)?.getElement(id)
        if (element == null) {
            renderedTextPanel.scrollToReference(id)
            return
        }
        scrollToOffset(element.startOffset)
    }

    /** Scroll so that the line with this offset in the text is at the top of the view. */
    private fun scrollToOffset(offset: Int) {
        val target = renderedTextPanel.modelToView2D(offset)?.bounds ?: return
        // Asking for a whole view's height puts the line at the top rather than just inside the bottom edge
        target.height = renderedTextPanel.visibleRect.height
        renderedTextPanel.scrollRectToVisible(target)
    }

    private fun browse(url: URL) {
        try {
            Desktop.getDesktop().browse(processLocalFiles(url.toURI()))
        } catch (ex: IOException) {
            ex.printStackTrace()
        } catch (ex: URISyntaxException) {
            ex.printStackTrace()
        }
    }

    private fun processLocalFiles(uri: URI): URI {
        val uriStr = uri.toString()
        return if (uriStr.startsWith("//localfiles/")) {
            try {
                Paths.get(System.getProperty("user.dir"), uriStr.substring(5)).toUri()
            } catch (e: Exception) {
                e.printStackTrace()
                uri
            }
        } else {
            uri
        }
    }

    companion object {
        /** Shared, so that a term searched for in one doc viewer is offered in the next. */
        private val findMemory = FindBar.Memory()
    }
}

/**
 * Adds the theme-dependent rules to the rendered html: link color, the heading rules, and the activity bar.
 * Spacing is theme independent and lives in [DocViewer.render]; font sizes come from [DocTextZoom].
 */
private fun JEditorPane.applyThemeStyles() {
    // Swing's default HTML stylesheet paints links pure blue, which is muddy on the dark theme
    val link = UIManager.getColor("Component.linkColor") ?: Color(0x2A, 0x9A, 0xB2)
    (document as? HTMLDocument)?.styleSheet?.apply {
        addRule("a { color: ${link.htmlHex}; }")
        addRule("h1 { border-bottom: 2px solid ${Theme.foreground.htmlHex}; }")
        addRule("h2 { border-left: 4px solid ${Theme.foreground.htmlHex}; }")
        addRule("h3 { color: ${Theme.mutedText.htmlHex}; }")
    }
}

private fun JEditorPane.applyFontSizes(zoom: Int) {
    (document as? HTMLDocument)?.styleSheet?.let { DocTextZoom.cssRules(zoom).forEach(it::addRule) }
}
