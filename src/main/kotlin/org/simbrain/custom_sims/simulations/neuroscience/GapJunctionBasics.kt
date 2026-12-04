/**
 * A first look at gap junctions: a coupled pair, which shows that current through a gap junction flows both
 * ways, and a short chain that shows the signal shrinking with distance. All cells use the continuous sigmoidal rule, whose integrated net activation is the membrane
 * potential the junctions read.
 */
package org.simbrain.custom_sims.simulations.neuroscience

import org.simbrain.custom_sims.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.*
import org.simbrain.network.updaterules.ContinuousSigmoidalRule
import org.simbrain.network.updaterules.ContinuousSigmoidalData
import org.simbrain.plot.barchart.BarChartComponent
import org.simbrain.plot.timeseries.TimeSeriesPlotComponent
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.util.updateAction
import org.simbrain.workspace.Workspace

val gapJunctionBasics = newSim("gap_junction_basics") {
    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Gap junctions")
    val network = networkComponent.network
    network.timeStep = 0.1

    fun cell(name: String, x: Int, y: Int) = Neuron(gapJunctionCellRule()).apply {
        label = name
        location = point(x, y)
    }

    val a = cell(CELL_A, 0, 0)
    val b = cell(CELL_B, 160, 0)
    val chain = List(CHAIN_LENGTH) { i -> cell("${i + 1}", i * 80 - 120, 160) }

    val junctions = listOf(GapJunction(a, b, INITIAL_CONDUCTANCE)) +
        chain.zipWithNext { left, right -> GapJunction(left, right, INITIAL_CONDUCTANCE) }
    junctions.forEach { it.upperBound = MAX_CONDUCTANCE }

    network.addNetworkModels(listOf(a, b) + chain, usePlacementManager = false)
    network.addNetworkModels(junctions, usePlacementManager = false)
    network.addNetworkModels(
        NetworkTextObject("Pair").apply { location = point(80, -50) },
        NetworkTextObject("Chain").apply { location = point(80, 110) },
        usePlacementManager = false
    )

    addTimeSeriesComponent(POTENTIAL_PLOT, listOf(CELL_A, CELL_B))
    BarChartComponent(CHAIN_PLOT).apply {
        model.autoRange = false
        model.setRange(0.0, 1.0)
        model.componentNames = chain.map { it.label!! }
    }.also { workspace.addWorkspaceComponent(it) }

    setUpGapJunctionBasics(workspace)

    addSidebarInfo(
        """
        # Gap junction basics

        A [gap junction](https://docs.simbrain.net/docs/network/gapJunctions.html) is an electrical connection
        between two neurons: a channel that lets current pass directly from one cell into the other. Unlike a
        synapse, it has no direction. Current flows from whichever cell has the higher membrane potential into the
        one with the lower, so the two cells pull each other's potentials together.

        This simulation shows a pair of cells joined by a gap junction, then how a signal spreads, and fades,
        along a chain of coupled cells.

        # Simulation Details

        All cells are leaky integrators (the
        [continuous sigmoidal](https://docs.simbrain.net/docs/network/neurons/contSigmoidal.html) rule). Each
        cell's membrane potential integrates its input and leaks back toward 0. Its activation, shown by its
        color, is a squashed version of the potential.

        A gap junction with conductance g adds a current g × (V other − V this) to each of its cells, where V is
        membrane potential. The currents are equal and opposite.

        The plots show membrane potentials. `Membrane potential` tracks cells A and B over time, and
        `Chain profile` shows the potential of each cell in the chain.

        ## Control Panel Settings

        - `Current into A`: Current injected into cell A, as if from an electrode.
        - `Current into B`: Current injected into cell B.
        - `Current into cell 1`: Current injected into the first cell of the chain.
        - `Conductance`: Conductance of every gap junction. At 0 the cells are uncoupled.

        # Activities

        ## Activity 1: Gap junctions go both ways
        1. Press play, then set `Current into A` to 1.
            - A's potential rises to about 0.67 and B follows to about 0.33. Current flows from A into B through
              the junction.
        2. Set `Current into A` to 0 and `Current into B` to 1.
            - Now B drives A: B settles near 0.67 and A near 0.33. A synapse only carries signals one way, from
              its source to its target. A gap junction has no source or target.

        ## Activity 2: Conductance
        1. Press play if the simulation is not running. Set `Current into A` to 1 and `Current into B` to 0.
        2. Raise `Conductance` to 5.
            - A and B move toward each other, settling near 0.55 and 0.45. A strong junction makes the pair act
              almost like one cell, sharing the current between them.
        3. Set `Conductance` to 0.
            - B falls to 0 and A rises to 1. The cells are uncoupled.

        ## Activity 3: Spread along a chain
        1. Press play if the simulation is not running. Set `Conductance` to 1 and `Current into cell 1` to 1.
            - Watch `Chain profile`. Each cell passes on a fraction of what it receives and loses the rest to
              leak, so potential falls off quickly: about 0.62, 0.24, 0.09, and nearly 0 by the end of the chain.
        2. Raise `Conductance` to 5.
            - The signal spreads further: cell 6 rises to about 0.06, and the profile flattens. Cell 1 drops to
              about 0.36, since more of its current now flows on down the chain.

        ## Explore further
        - Double-click a gap junction to edit it by itself, or select one and use the arrow keys to change its
          conductance.
        - Inject current into both cells of the pair at once. When their potentials are equal no current flows
          through the junction.
        - Try `Simulations > Neuroscience > Gap junctions > Coupled sheet (retina)` to see gap junctions spread signals across a
          two-dimensional sheet of cells.
        """.trimIndent(),
        width = 340
    )
}.registerReopenFunction { workspace -> setUpGapJunctionBasics(workspace) }

private const val CELL_A = "A"
private const val CELL_B = "B"
private const val CHAIN_LENGTH = 6
private const val INITIAL_CONDUCTANCE = 1.0
private const val MAX_CONDUCTANCE = 5.0
private const val POTENTIAL_PLOT = "Membrane potential"
private const val CHAIN_PLOT = "Chain profile"

/**
 * Leaky integrator whose activation is tanh of its membrane potential, so a cell at rest shows no activation and
 * activation tracks potential for small values.
 */
internal fun gapJunctionCellRule() = ContinuousSigmoidalRule().apply {
    timeConstant = 5.0
    leakConstant = 1.0
    lowerBound = -1.0
    upperBound = 1.0
}

internal fun Neuron.membranePotential() = (dataHolder as? ContinuousSigmoidalData)?.netActivation ?: 0.0

private suspend fun SimulationScope.setUpGapJunctionBasics(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val network = networkComponent.network
    fun neuron(name: String) = network.freeNeurons.first { it.label == name }
    val pair = listOf(CELL_A, CELL_B).map(::neuron)
    val (a, b) = pair
    val chain = (1..CHAIN_LENGTH).map { neuron("$it") }
    val junctions = network.getModels<GapJunction>()
    val potentialPlot = workspace.componentList.filterIsInstance<TimeSeriesPlotComponent>().first { it.name == POTENTIAL_PLOT }
    val chainPlot = workspace.componentList.filterIsInstance<BarChartComponent>().first { it.name == CHAIN_PLOT }

    network.updateManager.addAction(updateAction("Plot membrane potentials") {
        pair.forEachIndexed { i, cell -> potentialPlot.model.addData(i, network.time, cell.membranePotential()) }
        chainPlot.model.setBarValues(DoubleArray(chain.size) { chain[it].membranePotential() })
    })

    withGui {
        val controlPanel = createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addSlider("Current into A", 0.0, 1.0, a.bias, 0.1, toolTip = "Current injected into cell A.") {
                a.bias = it
            }
            addSlider("Current into B", 0.0, 1.0, b.bias, 0.1, toolTip = "Current injected into cell B.") {
                b.bias = it
            }
            addSlider("Current into cell 1", 0.0, 1.0, chain.first().bias, 0.1,
                toolTip = "Current injected into the first cell of the chain.") {
                chain.first().bias = it
            }
            addSlider("Conductance", 0.0, MAX_CONDUCTANCE, junctions.firstOrNull()?.conductance ?: INITIAL_CONDUCTANCE, 0.5,
                toolTip = "Conductance of every gap junction. At 0 the cells are uncoupled.") { g ->
                junctions.forEach { it.conductance = g }
            }
        }.awaitLayout()
        val networkWidth = 480
        place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, networkWidth, 360)
        val plotX = controlPanel.rightEdgeWithGap() + networkWidth + SIM_WINDOW_GAP
        place(potentialPlot, plotX, SIM_WINDOW_GAP, 420, 300)
        place(chainPlot, plotX, SIM_WINDOW_GAP + 300 + SIM_WINDOW_GAP, 420, 260)
    }
}
