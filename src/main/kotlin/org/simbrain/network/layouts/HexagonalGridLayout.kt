/** Lays neurons out in a grid with every other row offset by half a space. */
package org.simbrain.network.layouts

import org.simbrain.network.core.Neuron
import org.simbrain.util.propertyeditor.GuiEditable
import kotlin.math.sqrt

class HexagonalGridLayout() : Layout() {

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
        conditionallyDisabledBy = HexagonalGridLayout::autoColumns,
        order = 40
    )

    constructor(hSpacing: Double, vSpacing: Double, numColumns: Int) : this() {
        this.hSpacing = hSpacing
        this.vSpacing = vSpacing
        this.numColumns = numColumns
        this.autoColumns = false
    }

    override fun layoutNeurons(neurons: List<Neuron>) {
        if (neurons.isEmpty()) return
        val numCols = if (autoColumns) sqrt(neurons.size.toDouble()).toInt() else numColumns
        neurons.forEachIndexed { i, neuron ->
            val row = i / numCols
            val rowOffset = if (row % 2 == 0) hSpacing / 2 else 0.0
            neuron.setLocation(initialX + rowOffset + (i % numCols) * hSpacing, initialY + row * vSpacing)
        }
    }

    override val description: String get() = "Hex grid"

    override fun toString() = "Hexagonal grid layout"

    override fun copy() = HexagonalGridLayout(hSpacing, vSpacing, numColumns).also { it.autoColumns = autoColumns }

    companion object {
        const val DEFAULT_NUM_COLUMNS = 3
        const val DEFAULT_H_SPACING = 50.0
        const val DEFAULT_V_SPACING = 50.0
        const val DEFAULT_AUTO_COLS = true

        @JvmStatic
        fun layoutNeurons(neurons: List<Neuron>, hSpacing: Int, vSpacing: Int) {
            HexagonalGridLayout().also {
                it.hSpacing = hSpacing.toDouble()
                it.vSpacing = vSpacing.toDouble()
            }.layoutNeurons(neurons)
        }
    }
}
