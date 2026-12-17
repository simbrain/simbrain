package org.simbrain.docviewer

import org.simbrain.util.Theme
import org.simbrain.util.htmlHex
import org.simbrain.util.widgets.FindBar
import org.simbrain.workspace.gui.SimbrainDesktop
import java.awt.*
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

    init {
        add(JScrollPane(renderedTextPanel), BorderLayout.CENTER)
        add(findBar, BorderLayout.NORTH)
        findBar.bindOpenShortcut(this)
    }

    /** Scroll so that the element with this id, or the html anchor with this name, is at the top of the view. */
    private fun scrollToAnchor(id: String) {
        val element = (renderedTextPanel.document as? HTMLDocument)?.getElement(id)
        if (element == null) {
            renderedTextPanel.scrollToReference(id)
            return
        }
        val target = renderedTextPanel.modelToView2D(element.startOffset)?.bounds ?: return
        // Asking for a whole view's height puts the heading at the top rather than just inside the bottom edge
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
 * Sizes and spacing are theme independent and live in [DocViewer.render].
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
