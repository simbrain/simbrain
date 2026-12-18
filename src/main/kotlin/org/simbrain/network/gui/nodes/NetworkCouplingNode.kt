/**
 * Draws a [NetworkCoupling] as an arrow from the node of its source to the node of its target, with a label box on
 * the arrow that names the coupling or the transforms it sends through. The panel lays the arrow and the box out
 * with those of the other connectors, so that they keep clear of the layers and of each other. A coupling that can't
 * carry its value has its box tinted and says why in its tooltip.
 */
package org.simbrain.network.gui.nodes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import org.piccolo2d.PNode
import org.piccolo2d.util.PBounds
import org.simbrain.network.core.Connection
import org.simbrain.network.core.Layer
import org.simbrain.network.core.LocatableModel
import org.simbrain.network.core.NetworkCoupling
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.Neuron
import org.simbrain.network.gui.JoinedLayers
import org.simbrain.network.gui.LaidOutConnector
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.gui.createSelectionEditDialog
import org.simbrain.network.gui.createTooltipText
import org.simbrain.network.gui.dialogs.NetworkPreferences
import org.simbrain.util.*
import org.simbrain.util.piccolo.centerOn
import org.simbrain.util.widgets.BezierArrow
import org.simbrain.util.widgets.bezierArrow
import java.awt.Color
import java.awt.geom.CubicCurve2D
import java.awt.geom.Rectangle2D
import java.beans.PropertyChangeListener
import javax.swing.JPopupMenu

/**
 * @param sourceNode the node of the coupling's source
 * @param targetNode the node of the coupling's target
 */
class NetworkCouplingNode(
    networkPanel: NetworkPanel,
    val coupling: NetworkCoupling,
    private val sourceNode: ScreenElement,
    private val targetNode: ScreenElement
) : ScreenElement(networkPanel), LaidOutConnector {

    val interactionBox = CouplingInteractionBox(networkPanel)

    override val connectionDrawing = ConnectionDrawing(this)

    private val arrow: BezierArrow = bezierArrow {
        color = NetworkPreferences.couplingColor
        thickness = ARROW_THICKNESS
        padding {
            tail = END_GAP
            head = END_GAP + arrowSize
        }
        lateralOffset { 0.5 }
        lateralShift { lane() * BESIDE_ANOTHER }
    }

    /** The shaft of the arrow as last laid out, or null if no arrow can be drawn between the two nodes. */
    private var shaft: CubicCurve2D? = null

    private val joined = JoinedLayers({ sourceNode }, { targetNode })

    private val endMoved = PropertyChangeListener { requestLayout() }

    init {
        pickable = true
        connectionDrawing.addChild(arrow)
        addChild(interactionBox)
        updateText()

        coupling.events.labelChanged.on(Dispatchers.Swing) { _, _ -> updateText() }.untilDisposed()
        coupling.events.routeChanged.on(Dispatchers.Swing) { updateText() }.untilDisposed()
        coupling.events.failureChanged.on(Dispatchers.Swing) { interactionBox.showFailure() }.untilDisposed()
        coupling.events.enabledChanged.on(Dispatchers.Swing) { showEnabled() }.untilDisposed()
        showEnabled()
        // The ends can be nodes of any kind, and what they all do when they move or change size is tell Piccolo
        listOf(sourceNode, targetNode).forEach { end ->
            MOVE_PROPERTIES.forEach { end.addPropertyChangeListener(it, endMoved) }
        }
    }

    override fun dispose() {
        listOf(sourceNode, targetNode).forEach { end ->
            MOVE_PROPERTIES.forEach { end.removePropertyChangeListener(it, endMoved) }
        }
        super.dispose()
    }

    /** A coupling that is off is drawn faintly. */
    private fun showEnabled() {
        arrow.transparency = if (coupling.isEnabled) 1f else DISABLED_TRANSPARENCY
        interactionBox.transparency = if (coupling.isEnabled) 1f else DISABLED_TRANSPARENCY
    }

    /**
     * Where the arrow joins [end]. A synapse or gap junction is joined at the middle of its line rather than at its
     * node, which for a synapse is the dot beside its target neuron, where the arrowhead would lie under the neuron.
     */
    private fun outlineOf(end: ScreenElement): RectangleSides {
        val bounds = middleOfLine(end.model) ?: end.footprint
        return directionalOutlines(bounds, bounds)
    }

    private fun middleOfLine(model: NetworkModel): Rectangle2D? {
        val ends = (model as? Connection)?.endpoints?.filterIsInstance<LocatableModel>() ?: return null
        if (ends.size != 2 || ends[0] === ends[1]) return null
        val middle = line(ends[0].location, ends[1].location).p(0.5)
        return Rectangle2D.Double(middle.x - LINE_JOIN / 2, middle.y - LINE_JOIN / 2, LINE_JOIN, LINE_JOIN)
    }

    private fun updateText() {
        val transforms = coupling.transforms.joinToString(" \u2192 ") { it.displayLabel }
        interactionBox.setText(coupling.label?.takeIf { it.isNotEmpty() } ?: transforms.ifEmpty { "Coupling" })
        requestLayout()
    }

    /**
     * How many arrow widths to one side of the straight way between its two objects the arrow runs, so that it is
     * drawn beside whatever else joins them rather than on top of it: one over if a synapse, gap junction or weight
     * matrix joins them or a coupling runs the other way, and one further for each earlier coupling the same way.
     */
    private fun lane(): Int {
        val source = coupling.source
        val target = coupling.target
        val others = networkPanel.network.getModels<NetworkCoupling>().filter { it !== coupling }
        val sameWay = networkPanel.network.getModels<NetworkCoupling>()
            .takeWhile { it !== coupling }
            .count { it.source === source && it.target === target }
        val shared = others.any { it.source === target && it.target === source } || when {
            source is Neuron && target is Neuron -> source.fanOut[target] != null || target.fanOut[source] != null ||
                source.gapJunctions.any { it.connects(source, target) }
            source is Layer && target is Layer -> (source.outgoingConnectors + target.outgoingConnectors).any {
                (it.source === source && it.target === target) || (it.source === target && it.target === source)
            }
            else -> false
        }
        return sameWay + if (shared) 1 else 0
    }

    override fun layoutArrow(layers: List<Rectangle2D>) {
        joined.arrowDrawn()
        shaft = arrow.layout(
            outlineOf(sourceNode),
            outlineOf(targetNode),
            false,
            joined.blockers(layers)
        )
    }

    override fun arrowAffectedBy(layers: List<Rectangle2D>) =
        joined.changedSinceDrawn || arrow.affectedBy(joined.blockers(layers))

    override fun drawingToPlace(): ShaftItem? {
        val curve = shaft ?: return null
        return ShaftItem(curve, interactionBox.asShaftDrawing(), ownLayers = joined.footprints())
    }

    override fun placeDrawing(placement: ShaftPlacement?): Rectangle2D {
        val center = placement?.let { point(it.centerX, it.centerY) }
            ?: line(sourceNode.footprint.center2D, targetNode.footprint.center2D).p(0.5)
        interactionBox.centerOn(center.x, center.y)
        return interactionBox.asShaftDrawing().footprintAt(center.x, center.y, 0.0)
    }

    override fun refreshTheme() {
        super.refreshTheme()
        arrow.updateColor(NetworkPreferences.couplingColor)
    }

    override val isDraggable: Boolean = false

    override fun measureFootprint() = footprintOf(interactionBox.globalFullBounds)

    override val toolTipText: String
        get() = createTooltipText(coupling) {
            listOfNotNull(
                coupling.toString(),
                "Disabled".takeIf { !coupling.isEnabled },
                coupling.failure?.let { "Not carried: $it" } ?: coupling.sizeProblem
            ).joinToString("\n")
        }

    override val contextMenu: JPopupMenu
        get() = JPopupMenu().apply {
            add(networkPanel.networkActions.deleteAction)
            addSeparator()
            add(networkPanel.createAction(name = "Edit...") {
                propertyDialog?.display()
            })
        }

    override fun createEditDialog(): StandardDialog? = networkPanel.createSelectionEditDialog(coupling)

    override val propertyDialog: StandardDialog? get() = createEditDialog()

    override val model: NetworkCoupling get() = coupling

    override fun isIntersecting(bound: PBounds?): Boolean {
        if (bound == null) return false
        return arrow.globalBounds.intersects(bound) || interactionBox.globalBounds.intersects(bound)
    }

    inner class CouplingInteractionBox(net: NetworkPanel) : InteractionBox(net) {

        override val tabFillColor: Color
            get() = if (coupling.failure == null) super.tabFillColor else blend(super.tabFillColor, FAILURE_TINT, 0.35)

        fun showFailure() = applyThemeColors()

        override val toolTipText: String get() = this@NetworkCouplingNode.toolTipText

        override val contextMenu: JPopupMenu get() = this@NetworkCouplingNode.contextMenu

        override fun createEditDialog(): StandardDialog? = this@NetworkCouplingNode.createEditDialog()

        override val propertyDialog: StandardDialog? get() = this@NetworkCouplingNode.createEditDialog()

        override val isDraggable: Boolean get() = false

        override val model: NetworkCoupling get() = coupling
    }

    companion object {
        private const val ARROW_THICKNESS = 5f

        /** Space left between each end of the arrow and the node there. */
        private const val END_GAP = 4.0

        /** How far to one side the arrow runs when something else joins the same two objects. */
        private const val BESIDE_ANOTHER = 14.0

        private val MOVE_PROPERTIES = listOf(PNode.PROPERTY_TRANSFORM, PNode.PROPERTY_FULL_BOUNDS)

        private val FAILURE_TINT = Color(0xD9534F)

        private const val DISABLED_TRANSPARENCY = 0.35f

        /** Side of the square at the middle of a synapse or gap junction that an arrow to or from it joins. */
        private const val LINE_JOIN = 6.0
    }
}
