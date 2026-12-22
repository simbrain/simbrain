/**
 * A scroll pane with a small ⋮ button floating in its top right corner, for a menu that would otherwise only be
 * reachable by right-clicking. The button takes no room of its own, so the content should leave a right margin of
 * about [CornerMenuPane.CLEARANCE] pixels.
 */
package org.simbrain.util.widgets

import org.simbrain.util.Theme
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.geom.Ellipse2D
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JLayeredPane
import javax.swing.JScrollPane
import javax.swing.JViewport

/**
 * @param description the button's tooltip and accessible name
 * @param showMenu called with the button when it is pressed
 */
class CornerMenuPane(
    private val scrollPane: JScrollPane,
    description: String,
    showMenu: (JButton) -> Unit
) : JLayeredPane() {

    private val button = JButton(KebabIcon).apply {
        toolTipText = description
        accessibleContext.accessibleName = description
        // Leaves the focus in the content
        isFocusable = false
        margin = Insets(0, 0, 0, 0)
        putClientProperty("JButton.buttonType", "toolBarButton")
        // The default leaves more room at the sides, so the highlight would not be square
        putClientProperty("FlatLaf.style", "toolbar.spacingInsets: 1,1,1,1")
        addActionListener { showMenu(this) }
    }

    init {
        add(scrollPane, DEFAULT_LAYER as Any)
        add(button, PALETTE_LAYER as Any)
        // The default mode scrolls by copying pixels, which would drag a copy of the button along
        scrollPane.viewport.scrollMode = JViewport.SIMPLE_SCROLL_MODE
        // The viewport changes width when the scroll bar comes and goes
        scrollPane.viewport.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent?) = placeButton()
        })
    }

    override fun doLayout() {
        scrollPane.setBounds(0, 0, width, height)
        placeButton()
    }

    private fun placeButton() {
        val viewport = scrollPane.viewport
        button.setBounds(viewport.x + viewport.width - BUTTON_SIZE - 2, viewport.y + 2, BUTTON_SIZE, BUTTON_SIZE)
    }

    override fun getPreferredSize(): Dimension =
        if (isPreferredSizeSet) super.getPreferredSize() else scrollPane.preferredSize

    override fun getMinimumSize(): Dimension =
        if (isMinimumSizeSet) super.getMinimumSize() else scrollPane.minimumSize

    companion object {
        private const val BUTTON_SIZE = 20
        const val CLEARANCE = BUTTON_SIZE + 4
    }
}

/** Three stacked dots, muted until the mouse is over the button. */
private object KebabIcon : Icon {
    override fun getIconWidth() = 4
    override fun getIconHeight() = 12

    override fun paintIcon(c: Component, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = if ((c as? JButton)?.model?.isRollover == true) Theme.foreground else Theme.mutedText
        for (i in 0..2) g2.fill(Ellipse2D.Double(x + 0.5, y + i * 4.5, 3.0, 3.0))
        g2.dispose()
    }
}
