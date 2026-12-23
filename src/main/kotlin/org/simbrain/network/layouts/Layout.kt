/**
 * The base of the layouts, which arrange a set of neurons in different ways. Settings are declared with `GuiEditable`,
 * so dialogs and the command line both read them from the layout itself.
 */
package org.simbrain.network.layouts

import org.simbrain.network.core.Neuron
import org.simbrain.util.UserParameter
import org.simbrain.util.propertyeditor.CopyableObject
import java.awt.geom.Point2D

abstract class Layout : CopyableObject {

    protected var initialX: Double = 0.0
    protected var initialY: Double = 0.0

    abstract val description: String

    override val name: String get() = description

    abstract fun layoutNeurons(neurons: List<Neuron>)

    fun setInitialLocation(initialPoint: Point2D) {
        initialX = initialPoint.x
        initialY = initialPoint.y
    }

    abstract override fun copy(): Layout

    override fun getTypeList(): List<Class<out CopyableObject>> = TYPE_LIST

    /** Holds a layout so that a property editor can offer a choice of type. */
    class LayoutEditor : CopyableObject {

        @UserParameter(label = "Layout")
        var layout: Layout = GridLayout()

        override val name: String get() = "Layout"

        override fun copy() = LayoutEditor().also { it.layout = layout.copy() }
    }

    companion object {
        val TYPE_LIST: List<Class<out Layout>> =
            listOf(LineLayout::class.java, GridLayout::class.java, HexagonalGridLayout::class.java)
    }
}
