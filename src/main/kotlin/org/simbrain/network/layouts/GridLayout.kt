/** Lays neurons out in a grid, left to right and top to bottom. */
package org.simbrain.network.layouts

import org.simbrain.network.core.Neuron
import org.simbrain.util.propertyeditor.GuiEditable
import kotlin.math.sqrt

class GridLayout() : Layout() {

    var hSpacing: Double by GuiEditable(
        initValue = DEFAULT_H_SPACING,
        label = "Horizontal spacing",
        description = "Horizontal spacing between neurons",
        order = 10
    )

    var vSpacing: Double by GuiEditable(
        initValue = DEFAULT_V_SPACING,
        label = "Vertical spacing",
        description = "Vertical spacing between neurons",
        order = 20
    )

    var autoColumns: Boolean by GuiEditable(
        initValue = DEFAULT_AUTO_COLS,
        label = "Auto columns",
        description = "If true, set the number of columns automatically to get a square or nearly-square grid",
        order = 30
    )

    var numColumns: Int by GuiEditable(
        initValue = DEFAULT_NUM_COLUMNS,
        label = "Number of columns",
        description = "Number of columns in the grid",
        min = 1,
        conditionallyDisabledBy = GridLayout::autoColumns,
        order = 40
    )

    /** Chooses the number of columns automatically. */
    constructor(hSpacing: Double, vSpacing: Double) : this() {
        this.hSpacing = hSpacing
        this.vSpacing = vSpacing
    }

    constructor(hSpacing: Double, vSpacing: Double, numColumns: Int) : this(hSpacing, vSpacing) {
        this.numColumns = numColumns
        this.autoColumns = false
    }

    override fun layoutNeurons(neurons: List<Neuron>) {
        val numCols = when {
            !autoColumns -> numColumns
            neurons.size > 3 -> sqrt(neurons.size.toDouble()).toInt()
            // Better-looking results for 3 or fewer neurons
            else -> 2
        }
        neurons.forEachIndexed { i, neuron ->
            neuron.setLocation(initialX + (i % numCols) * hSpacing, initialY + (i / numCols) * vSpacing)
        }
    }

    override val description: String get() = "Grid"

    override fun toString() = "Grid layout"

    override fun copy() = GridLayout(hSpacing, vSpacing, numColumns).also { it.autoColumns = autoColumns }

    companion object {
        const val DEFAULT_NUM_COLUMNS = 3
        const val DEFAULT_H_SPACING = 50.0
        const val DEFAULT_V_SPACING = 50.0
        const val DEFAULT_AUTO_COLS = true
    }
}
