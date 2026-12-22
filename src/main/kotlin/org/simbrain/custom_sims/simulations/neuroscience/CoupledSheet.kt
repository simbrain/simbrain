/**
 * A sheet of cells coupled to their neighbors by gap junctions, framed as retinal horizontal cells. A grid of
 * clamped light cells drives the sheet one to one, so students can paint light with the wand and watch the
 * coupling spread and blur it. An optional blind spot, a patch with no light cells, sets a small challenge:
 * light a cell whose own light input is missing, using as few lit cells as possible.
 */
package org.simbrain.custom_sims.simulations.neuroscience

import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import org.piccolo2d.PNode
import org.piccolo2d.util.PPaintContext
import org.simbrain.custom_sims.*
import org.simbrain.custom_sims.simulations.leabra.CORRECT_COLOR
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.*
import org.simbrain.network.gui.MouseEventHandler
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.updaterules.LinearRule
import org.simbrain.util.NetworkTheme
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.util.updateAction
import org.simbrain.workspace.Workspace
import java.awt.BasicStroke
import java.awt.geom.Ellipse2D
import javax.swing.JCheckBox
import javax.swing.JToggleButton

val coupledSheet = newSim("gap_junction_coupled_sheet") {
    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Coupled sheet")
    val network = networkComponent.network
    network.timeStep = 0.1

    val lightCells = mutableMapOf<Pair<Int, Int>, Neuron>()
    val sheetCells = mutableMapOf<Pair<Int, Int>, Neuron>()
    for (row in 0 until SIZE) {
        for (col in 0 until SIZE) {
            lightCells[row to col] = lightCell(row, col)
            sheetCells[row to col] = Neuron(gapJunctionCellRule()).apply {
                location = point(SHEET_X + col * SPACING, row * SPACING)
            }
        }
    }
    network.addNetworkModels((lightCells.values + sheetCells.values).toList(), usePlacementManager = false)

    val synapses = lightCells.map { (cell, light) -> lightSynapse(light, sheetCells.getValue(cell)) }
    val junctions = sheetCells.flatMap { (cell, neuron) ->
        val (row, col) = cell
        listOfNotNull(sheetCells[row to col + 1], sheetCells[row + 1 to col]).map { neighbor ->
            GapJunction(neuron, neighbor, INITIAL_CONDUCTANCE).apply { upperBound = MAX_CONDUCTANCE }
        }
    }
    network.addNetworkModels(synapses + junctions, usePlacementManager = false)

    val gridWidth = (SIZE - 1) * SPACING
    network.addNetworkModels(
        NetworkTextObject("Light (photoreceptors)").apply { location = point(gridWidth / 2, -50) },
        NetworkTextObject("Horizontal cells").apply { location = point(SHEET_X + gridWidth / 2, -50) },
        NetworkTextObject("").apply {
            label = STATUS
            fontSize = 14
            location = point(SHEET_X + gridWidth / 2, gridWidth + 50)
        },
        usePlacementManager = false
    )

    setUpCoupledSheet(workspace)

    addSidebarInfo(
        """
        # Coupled sheet (retina)

        In the retina, horizontal cells are joined to their neighbors by
        [gap junctions](https://docs.simbrain.net/docs/network/gapJunctions.html), forming a continuous sheet. Each
        horizontal cell gets input from the photoreceptors above it, but through the junctions it also feels the
        light falling on its neighbors, their neighbors, and so on. So each horizontal cell reports the average
        light over a region much wider than itself, a blurred copy of the image.

        Here you paint light onto a grid of photoreceptors and watch the horizontal cell sheet spread it out.

        # Simulation Details

        Each light cell drives the horizontal cell in the same position. Each horizontal cell is joined by a gap
        junction to the cells above, below, left, and right of it. As in [Gap junction basics](<sim:Gap junction basics>), the horizontal
        cells are leaky integrators, so a signal fades as it spreads. Colors show activation, a squashed version of
        membrane potential.

        In the retina, the blurred signal from horizontal cells is fed back and subtracted from the photoreceptor
        signal, which sharpens edges. Coupling strength is not fixed either: dopamine, released in bright light,
        weakens the junctions between horizontal cells. The `Conductance` slider plays that role here.

        Real photoreceptors and horizontal cells are hyperpolarized by light. Here light makes potentials
        positive, which is easier to read.

        Checking `Blind spot` removes the 3 by 3 block of light cells in the middle of the grid, so the
        horizontal cells under it get no light input of their own. The eye's blind spot, where
        the optic nerve leaves, likewise has no photoreceptors. In a real eye it has no horizontal cells either;
        here only the light cells are missing.

        ## Control Panel Settings

        - `Paint light`: Turn the [wand](https://docs.simbrain.net/docs/network/wand/) on or off. While it is on,
          drag over the light cells to light them, and hold Shift while dragging to turn them off. The `d` and `s`
          keys also turn it on and off.
        - `Conductance`: Conductance of every gap junction. At 0 the horizontal cells are uncoupled.
        - `Light all`: Turn on every light cell.
        - `Light left half`: Light the left half of the grid, making an edge.
        - `Clear light`: Turn off every light cell.
        - `Blind spot`: Remove the light cells in the middle of the grid.
        - `Game mode`: Start the game in [Activity 4](#activity-4-game-light-the-blind-spot). This turns on the blind spot, circles the horizontal cell
          under its center, and shows that cell's membrane potential and the number of light cells in use below
          the horizontal cells.

        # Activities

        ## Activity 1: Paint a spot
        1. Press play. Press `Paint light` and drag over a few cells in a corner of the light grid. Hold Shift
           while dragging to erase.
            - The horizontal cells under the spot respond, and so do their neighbors, more faintly with distance.
        2. Set `Conductance` to 0.
            - Only the cells directly under the light respond. The image is copied without blur.
        3. Raise `Conductance` to 5.
            - The spot spreads further and its center gets dimmer, as its current is shared with more cells.

        ## Activity 2: Blur an edge
        1. Press play if the simulation is not running. Press `Clear light`, then `Light left half`.
            - The horizontal cells change gradually across the edge rather than all at once. Signal leaks across
              the edge into the dark side.
        2. Move `Conductance` between 0 and 5.
            - The higher the conductance, the wider and smoother the transition.

        ## Activity 3: Fill in the blind spot
        1. Press play if the simulation is not running. Check `Blind spot`, then press `Light all`.
            - The horizontal cells under the blind spot light up too, though no light reaches them directly.
              Their signal arrives through the sheet from their lit neighbors.
        2. Lower `Conductance` toward 0.
            - The middle of the blind spot stays dimmest, since it is furthest from any light, and at 0 the whole
              blind spot goes dark.

        ## Activity 4: Game: light the blind spot
        The goal is to bring the circled cell, under the middle of the blind spot, to a membrane potential of
        0.5, using as few light cells as you can.
        1. Check `Game mode`, press `Clear light`, and press play.
        2. Use `Paint light` to light cells around the blind spot, and adjust `Conductance`.
            - The line below the horizontal cells shows the circled cell's potential and how many light cells you
              are using. It changes to `✓ REACHED` when the goal is met.
        3. Try to use fewer light cells. It can be done with about 70.

        ## Explore further
        - In game mode, light just the ring of cells around the blind spot, then raise `Conductance`. The circled
          cell gets dimmer, not brighter. Why? Where does the current go?
        - Try [Gap junction basics](<sim:Gap junction basics>) to see how two coupled cells behave.
        - Try [Traveling waves](<sim:Traveling waves>) to see what happens when the cells can
          spike.

        # References

        Bloomfield, S. A., & Völgyi, B. (2009).
        [_The diverse functional roles and regulation of neuronal gap junctions in the retina_](https://doi.org/10.1038/nrn2636).
        Nature Reviews Neuroscience, 10(7), 495–506.
        """.trimIndent(),
        width = 340
    )
}.registerReopenFunction { workspace -> setUpCoupledSheet(workspace) }

private const val SIZE = 13
private const val CENTER = SIZE / 2
private const val SPACING = 36
private const val SHEET_X = (SIZE - 1) * SPACING + 150
private const val INITIAL_CONDUCTANCE = 1.0
private const val MAX_CONDUCTANCE = 5.0
private const val GOAL_POTENTIAL = 0.5
private const val STATUS = "Status"

/** The 3 by 3 patch at the center of the grid, whose light cells the `Blind spot` checkbox removes. */
private fun inBlindSpot(row: Int, col: Int) = row in CENTER - 1..CENTER + 1 && col in CENTER - 1..CENTER + 1

private fun lightCell(row: Int, col: Int) = Neuron(LinearRule().apply {
    lowerBound = 0.0
    upperBound = 1.0
}).apply {
    clamped = true
    location = point(col * SPACING, row * SPACING)
}

private fun lightSynapse(light: Neuron, sheetCell: Neuron) = Synapse(light, sheetCell).apply { strength = 1.0 }

private fun Neuron.gridCell(originX: Int) =
    ((location.y / SPACING).roundToInt()) to (((location.x - originX) / SPACING).roundToInt())

private fun Network.lightCells() = freeNeurons.filter { it.clamped }

private fun Network.sheetCell(row: Int, col: Int) = freeNeurons.first { !it.clamped && it.gridCell(SHEET_X) == row to col }

/** The horizontal cell under the center of the blind spot. */
internal fun coupledSheetTarget(network: Network) = network.sheetCell(CENTER, CENTER)

/** The blind spot is on when the light cell at its center is missing. */
internal fun hasBlindSpot(network: Network) = network.lightCells().none { it.gridCell(0) == CENTER to CENTER }

/**
 * Removes the light cells in the blind spot, with their synapses, or puts them back. A saved workspace keeps
 * whichever state it was in.
 */
internal suspend fun setBlindSpot(network: Network, on: Boolean) {
    if (on == hasBlindSpot(network)) return
    if (on) {
        network.deleteModels(network.lightCells().filter { cell -> cell.gridCell(0).let { (r, c) -> inBlindSpot(r, c) } })
    } else {
        val restored = (CENTER - 1..CENTER + 1).flatMap { row -> (CENTER - 1..CENTER + 1).map { col -> lightCell(row, col) } }
        network.addNetworkModels(restored, usePlacementManager = false)
        network.addNetworkModels(restored.map { light ->
            val (row, col) = light.gridCell(0)
            lightSynapse(light, network.sheetCell(row, col)).apply { isVisible = false }
        }, usePlacementManager = false)
    }
}

private suspend fun SimulationScope.setUpCoupledSheet(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val network = networkComponent.network
    val target = coupledSheetTarget(network)
    val junctions = network.getModels<GapJunction>()
    val texts = network.getModels<NetworkTextObject>()
    val status = texts.first { it.label == STATUS }.apply { text = "" }
    var blindSpot = hasBlindSpot(network)
    var gameMode = false
    var goalRing: GoalRing? = null

    suspend fun showGame(show: Boolean) {
        gameMode = show
        status.text = ""
        withContext(Dispatchers.Swing) { goalRing?.visible = show }
    }

    network.updateManager.addAction(updateAction("Update game status") {
        if (!gameMode) return@updateAction
        val potential = target.membranePotential()
        val lit = network.lightCells().count { it.activation > 0.5 }
        if (potential >= GOAL_POTENTIAL) {
            status.color = CORRECT_COLOR
            status.text = "✓ REACHED with %d light cells".format(lit)
        } else {
            status.color = null
            status.text = "Cell under blind spot: %.2f (goal %.2f) · Light cells used: %d".format(potential, GOAL_POTENTIAL, lit)
        }
    })

    withGui {
        val networkPanel = getNetworkPanel(networkComponent)
        val controlPanel = createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addComponent(wandToggleButton(networkPanel, "Paint light",
                "Turn on the wand to paint light onto the light cells. Hold Shift while painting to erase."))
            addSlider("Conductance", 0.0, MAX_CONDUCTANCE, junctions.firstOrNull()?.conductance ?: INITIAL_CONDUCTANCE, 0.5,
                toolTip = "Conductance of every gap junction. At 0 the horizontal cells are uncoupled.") { g ->
                junctions.forEach { it.conductance = g }
            }
            addButton("Light all") { network.lightCells().forEach { it.activation = 1.0 } }
                .apply { toolTipText = "Turn on every light cell." }
            addButton("Light left half") {
                val middle = (SIZE - 1) * SPACING / 2.0
                network.lightCells().forEach { if (it.location.x < middle) it.activation = 1.0 }
            }.apply { toolTipText = "Light the left half of the grid, making an edge." }
            addButton("Clear light") { network.lightCells().forEach { it.activation = 0.0 } }
                .apply { toolTipText = "Turn off every light cell." }
            addSeparator()
            lateinit var gameBox: JCheckBox
            val blindSpotBox = addCheckBox("Blind spot", blindSpot,
                toolTip = "Remove the light cells in the middle of the grid.") {
                setBlindSpot(network, it)
                blindSpot = it
                if (!it && gameMode) {
                    showGame(false)
                    withContext(Dispatchers.Swing) { gameBox.isSelected = false }
                }
            }
            gameBox = addCheckBox("Game mode", false,
                toolTip = "Try to light the cell under the blind spot with as few light cells as possible.") {
                if (it && !blindSpot) {
                    setBlindSpot(network, true)
                    blindSpot = true
                    withContext(Dispatchers.Swing) { blindSpotBox.isSelected = true }
                }
                showGame(it)
            }
        }.awaitLayout()
        place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, 1000, 560)
        networkPanel.freeWeightsVisible = false
        goalRing = withContext(Dispatchers.Swing) {
            GoalRing(target.location.x, target.location.y).also {
                it.visible = gameMode
                networkPanel.canvas.layer.addChild(it)
            }
        }
    }
}

/**
 * Turns the network's wand on and off, so painting is offered on screen rather than left to the `d` key. It follows
 * the network's mode, so it pops up again when the student presses `s` or picks another tool.
 */
internal fun wandToggleButton(networkPanel: NetworkPanel, text: String, toolTip: String) = JToggleButton(text).apply {
    toolTipText = toolTip
    isSelected = networkPanel.mouseCursor == MouseEventHandler.MouseCursor.Wand
    addActionListener {
        if (isSelected) {
            networkPanel.wandEventHandler.refreshCursor()
            networkPanel.mouseCursor = MouseEventHandler.MouseCursor.Wand
        } else {
            networkPanel.mouseCursor = MouseEventHandler.MouseCursor.Selection
        }
    }
    networkPanel.addPropertyChangeListener("editMode") {
        isSelected = it.newValue == MouseEventHandler.MouseCursor.Wand
    }
}

/**
 * A ring around the goal cell in game mode, drawn in the network theme's text color so it reads like the labels.
 */
private class GoalRing(centerX: Double, centerY: Double) : PNode() {
    init {
        setBounds(centerX - RADIUS - STROKE, centerY - RADIUS - STROKE, 2 * (RADIUS + STROKE), 2 * (RADIUS + STROKE))
        pickable = false
    }

    override fun paint(paintContext: PPaintContext) {
        val g = paintContext.graphics
        g.color = NetworkTheme.current.valueText
        g.stroke = BasicStroke(STROKE.toFloat())
        g.draw(Ellipse2D.Double(x + STROKE, y + STROKE, 2 * RADIUS, 2 * RADIUS))
    }

    companion object {
        const val RADIUS = 17.0
        const val STROKE = 2.5
    }
}
