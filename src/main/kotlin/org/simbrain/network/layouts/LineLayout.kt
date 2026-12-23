/** Lays neurons out in a line. */
package org.simbrain.network.layouts

import org.simbrain.network.core.Neuron
import org.simbrain.util.propertyeditor.GuiEditable

class LineLayout() : Layout() {

    enum class LineOrientation(private val label: String) {
        VERTICAL("Vertical"),
        HORIZONTAL("Horizontal");

        override fun toString() = label
    }

    var orientation: LineOrientation by GuiEditable(
        initValue = DEFAULT_LINE_ORIENTATION,
        label = "Orientation",
        description = "Horizontal or vertical",
        order = 10
    )

    var spacing: Double by GuiEditable(
        initValue = DEFAULT_SPACING,
        label = "Spacing",
        description = "Spacing between neurons",
        order = 20
    )

    constructor(orientation: LineOrientation) : this(DEFAULT_SPACING, orientation)

    constructor(spacing: Double, orientation: LineOrientation) : this() {
        this.spacing = spacing
        this.orientation = orientation
    }

    constructor(x: Double, y: Double, spacing: Double, orientation: LineOrientation) : this(spacing, orientation) {
        initialX = x
        initialY = y
    }

    override fun layoutNeurons(neurons: List<Neuron>) {
        neurons.forEachIndexed { i, neuron ->
            when (orientation) {
                LineOrientation.VERTICAL -> neuron.setLocation(initialX, initialY + i * spacing)
                LineOrientation.HORIZONTAL -> neuron.setLocation(initialX + i * spacing, initialY)
            }
        }
    }

    override val description: String get() = "Line"

    override fun toString() = "Line layout"

    override fun copy() = LineLayout(spacing, orientation)

    companion object {
        val DEFAULT_LINE_ORIENTATION = LineOrientation.HORIZONTAL
        const val DEFAULT_SPACING = 40.0
    }
}
