/**
 * Shared pieces of the coupling demos. Couplings are workspace objects and are not drawn on a network, so
 * [CouplingArrow] draws one as a dashed arrow from producer to consumer, labeled with the coupling's current transform
 * chain. The arrows are GUI overlays, rebuilt by each demo's setup function, and are not saved with the network.
 */
package org.simbrain.custom_sims.simulations.feature_demos.couplings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import org.piccolo2d.PNode
import org.piccolo2d.util.PPaintContext
import org.simbrain.network.NetworkComponent
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.gui.nodes.ScreenElement
import org.simbrain.util.NetworkTheme
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.couplings.CouplingManager
import java.awt.BasicStroke
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * A dashed arrow from [from] to [to] standing for the coupling between [fromModel] and [toModel]. Its label lists the
 * coupling's transforms, one per line, read from [couplingManager] when painted, so edits made in the coupling manager
 * show up here. It follows both nodes when they move.
 */
class CouplingArrow(
    private val from: PNode,
    private val to: PNode,
    private val fromModel: Any,
    private val toModel: Any,
    private val couplingManager: CouplingManager
) : PNode() {

    private var start = Point2D.Double()
    private var end = Point2D.Double()

    init {
        pickable = false
        from.onMoved(::update)
        to.onMoved(::update)
        update()
    }

    private val coupling
        get() = couplingManager.couplings.firstOrNull {
            it.producer.baseObject == fromModel && it.consumer.baseObject == toModel
        }

    private val labelLines: List<String>
        get() = coupling?.transforms?.map { it.displayLabel }?.ifEmpty { listOf("No transform") } ?: emptyList()

    fun update() {
        val a = from.globalFullBounds
        val b = to.globalFullBounds
        start = a.edgeToward(b.center, END_GAP)
        end = b.edgeToward(a.center, END_GAP)
        repaint()
        val box = Rectangle2D.Double().apply { setFrameFromDiagonal(start, end) }
        val label = labelBox()
        box.add(label)
        setBounds(box.x - HEAD, box.y - HEAD, box.width + 2 * HEAD, box.height + 2 * HEAD)
        repaint()
    }

    private fun labelBox(): Rectangle2D {
        val lines = labelLines
        val width = lines.maxOfOrNull { FONT.getStringBounds(it, FRC).width } ?: 0.0
        val height = lines.size * LINE_HEIGHT
        val mid = Point2D.Double((start.x + end.x) / 2, (start.y + end.y) / 2)
        return Rectangle2D.Double(mid.x - width / 2 - PAD, mid.y - height / 2 - PAD, width + 2 * PAD, height + 2 * PAD)
    }

    override fun paint(paintContext: PPaintContext) {
        if (coupling == null) return
        val g = paintContext.graphics
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        val theme = NetworkTheme.current
        g.color = theme.nodeOutline
        g.stroke = BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(6f, 4f), 0f)
        g.draw(Line2D.Double(start, end))
        val angle = atan2(end.y - start.y, end.x - start.x)
        g.fill(Path2D.Double().apply {
            moveTo(end.x, end.y)
            lineTo(end.x - HEAD * cos(angle - HEAD_ANGLE), end.y - HEAD * sin(angle - HEAD_ANGLE))
            lineTo(end.x - HEAD * cos(angle + HEAD_ANGLE), end.y - HEAD * sin(angle + HEAD_ANGLE))
            closePath()
        })
        val lines = labelLines
        if (lines.isEmpty()) return
        val box = labelBox()
        g.color = theme.canvasBackground
        g.fill(box)
        g.color = theme.valueText
        g.font = FONT
        lines.forEachIndexed { i, line ->
            val x = box.centerX - FONT.getStringBounds(line, FRC).width / 2
            val baseline = box.y + PAD + (i + 1) * LINE_HEIGHT - 3
            g.drawString(line, x.toFloat(), baseline.toFloat())
        }
    }

    companion object {
        private val FONT = Font(Font.SANS_SERIF, Font.PLAIN, 12)
        private val FRC = FontRenderContext(null, true, true)
        private const val LINE_HEIGHT = 15.0
        private const val PAD = 3.0
        private const val END_GAP = 6.0
        private const val HEAD = 9.0
        private const val HEAD_ANGLE = 0.4
    }
}

/**
 * Draw a [CouplingArrow] on [networkPanel] for each pair of models in [networkComponent], by default every coupling between two network
 * models, behind the network's nodes, and redraw them
 * whenever a coupling is added, removed, or given new transforms. An arrow whose coupling is gone is not drawn. The
 * listeners stop when the network component is removed or the workspace is cleared.
 */
suspend fun addCouplingArrows(
    workspace: Workspace,
    networkComponent: NetworkComponent,
    networkPanel: NetworkPanel,
    pairs: List<Pair<NetworkModel, NetworkModel>> = workspace.couplingManager.couplings.mapNotNull {
        val from = it.producer.baseObject as? NetworkModel
        val to = it.consumer.baseObject as? NetworkModel
        if (from != null && to != null) from to to else null
    }
): List<CouplingArrow> {
    val couplingManager = workspace.couplingManager
    val nodes = pairs.map { (a, b) ->
        networkPanel.modelNodeMap.get<ScreenElement>(a) to networkPanel.modelNodeMap.get<ScreenElement>(b)
    }
    val arrows = withContext(Dispatchers.Swing) {
        nodes.zip(pairs).map { (nodePair, modelPair) ->
            CouplingArrow(nodePair.first, nodePair.second, modelPair.first, modelPair.second, couplingManager)
                .also { networkPanel.canvas.layer.addChild(0, it) }
        }.also { networkPanel.canvas.repaint() }
    }
    fun refresh() {
        arrows.forEach { it.update() }
        networkPanel.canvas.repaint()
    }
    val events = couplingManager.events
    val jobs = listOf(
        events.couplingChanged.on { refresh() },
        events.couplingAdded.on { refresh() },
        events.couplingRemoved.on { refresh() },
        events.couplingsRemoved.on { refresh() },
    )
    val lifecycle = mutableListOf<Job>()
    fun stop() {
        (jobs + lifecycle).forEach { it.cancel() }
    }
    lifecycle += workspace.events.workspaceCleared.on { stop() }
    lifecycle += workspace.events.componentRemoved.on { if (it === networkComponent) stop() }
    return arrows
}

private val updateLock = Mutex()

/**
 * Run one workspace update when the workspace is stopped, so a control's effect shows without pressing play.
 * Controls can call this many times at once, as when a slider is dragged, so updates are taken one at a time and
 * each sees whether the workspace is running only once the previous one has finished.
 */
suspend fun Workspace.updateIfStopped() {
    updateLock.withLock {
        if (!updater.isRunning) iterateSuspend(1)
    }
}

private val Rectangle2D.center get() = Point2D.Double(centerX, centerY)

/**
 * Where a line from this rectangle's center toward [target] leaves the rectangle, pushed [gap] further along.
 */
private fun Rectangle2D.edgeToward(target: Point2D, gap: Double): Point2D.Double {
    val dx = target.x - centerX
    val dy = target.y - centerY
    val length = hypot(dx, dy)
    if (length == 0.0) return center
    val t = min(
        if (dx == 0.0) Double.MAX_VALUE else (width / 2) / abs(dx),
        if (dy == 0.0) Double.MAX_VALUE else (height / 2) / abs(dy)
    )
    return Point2D.Double(centerX + dx * t + dx / length * gap, centerY + dy * t + dy / length * gap)
}

private fun PNode.onMoved(action: () -> Unit) {
    addPropertyChangeListener(PNode.PROPERTY_FULL_BOUNDS) { SwingUtilities.invokeLater { action() } }
    addPropertyChangeListener(PNode.PROPERTY_TRANSFORM) { SwingUtilities.invokeLater { action() } }
}
