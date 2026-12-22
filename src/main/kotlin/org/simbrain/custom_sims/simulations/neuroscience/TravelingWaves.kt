/**
 * A sheet of excitable FitzHugh-Nagumo cells coupled to their neighbors by gap junctions. A large enough kick
 * starts a wave that travels across the whole sheet without fading, and waves that meet cancel each other.
 * Students start waves by painting with the wand.
 */
package org.simbrain.custom_sims.simulations.neuroscience

import org.simbrain.custom_sims.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.*
import org.simbrain.network.updaterules.FitzHughData
import org.simbrain.network.updaterules.FitzhughNagumo
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.workspace.Workspace

val travelingWaves = newSim("gap_junction_traveling_waves") {
    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Traveling waves")
    val network = networkComponent.network
    network.timeStep = 0.1

    val cells = List(WAVE_SIZE) { row ->
        List(WAVE_SIZE) { col ->
            Neuron(FitzhughNagumo()).apply { location = point(col * WAVE_SPACING, row * WAVE_SPACING) }
        }
    }
    val junctions = cells.indices.flatMap { row ->
        cells.indices.flatMap { col ->
            listOfNotNull(
                cells[row].getOrNull(col + 1)?.let { GapJunction(cells[row][col], it, WAVE_INITIAL_CONDUCTANCE) },
                cells.getOrNull(row + 1)?.let { GapJunction(cells[row][col], it[col], WAVE_INITIAL_CONDUCTANCE) }
            )
        }
    }
    junctions.forEach { it.upperBound = WAVE_MAX_CONDUCTANCE }
    network.addNetworkModels(cells.flatten(), usePlacementManager = false)
    network.addNetworkModels(junctions, usePlacementManager = false)
    restSheet(network)

    setUpTravelingWaves(workspace)

    addSidebarInfo(
        """
        # Traveling waves

        In [Coupled sheet (retina)](<sim:Coupled sheet (retina)>) the cells were passive, so a signal faded as it spread. Here each cell is excitable: a big enough kick sets off a brief
        spike of its own. A spiking cell pushes current into its neighbors through gap junctions, they spike in
        turn, and a wave crosses the whole sheet without fading.

        Waves like this travel through heart muscle, whose cells are coupled by gap junctions, and keep it
        beating in step.

        # Simulation Details

        Each cell uses the [FitzHugh-Nagumo](https://docs.simbrain.net/docs/network/neurons/fitzhughNagumo.html)
        rule, a simple model of a spike. Its activation is a voltage-like variable that rests near −1.2 (blue)
        and spikes up to about 1.8 (red). A second, hidden recovery variable then holds the cell below rest for a
        while, during which it cannot spike again.

        Each cell is joined to its four neighbors by gap junctions.

        ## Control Panel Settings

        - `Paint`: Turn the [wand](https://docs.simbrain.net/docs/network/wand/) on or off. While it is on, drag
          over cells to kick them. The `d` and `s` keys also turn it on and off.
        - `Conductance`: Conductance of every gap junction.
        - `Reset`: Return every cell to rest.

        # Activities

        ## Activity 1: A wave
        1. Press play. Press `Paint` and scribble over a small patch near the middle, about three cells across.
            - A ring of red spreads out to the edges of the sheet. Unlike the signal in the retina sheet, it
              does not fade with distance: each cell it reaches spikes fully and passes the spike on.

        ## Activity 2: Too small to spread
        1. Click once on a cell, without dragging.
            - The cells you kicked turn red, then fade back to blue. A few cells cannot push their neighbors past
              threshold, so the kick leaks away. A wave needs a big enough start.

        ## Activity 3: Collisions
        1. Paint two patches on opposite sides of the sheet.
            - Two rings grow toward each other. Where they meet they vanish, instead of passing through each
              other as water waves would. Why? Behind each wave the cells are still recovering and cannot spike,
              so each wave runs into the other's wake.

        ## Activity 4: Conductance
        1. Set `Conductance` to 0.2 and start a wave. Then set it to 0.5 and start another.
            - Stronger coupling makes waves travel faster, since each spiking cell pushes current into its
              neighbors faster.
        2. Set `Conductance` to 1 and paint a patch about three cells across, as in [Activity 1](#activity-1-a-wave).
            - It may fizzle. Strong coupling also drains a small patch's current into its resting neighbors
              before they can spike. Paint a bigger patch and a wave starts.
        3. Set `Conductance` to 0 and paint a patch.
            - Nothing spreads. The cells spike, with no way to pass it on.

        ## Explore further
        - Start a wave, and as soon as it has passed, paint a patch right behind it. Does a second wave follow?
          Try again a little later.
        """.trimIndent(),
        width = 340
    )
}.registerReopenFunction { workspace -> setUpTravelingWaves(workspace) }

internal const val WAVE_SIZE = 25
internal const val WAVE_SPACING = 32
internal const val WAVE_INITIAL_CONDUCTANCE = 0.5
private const val WAVE_MAX_CONDUCTANCE = 1.0
private const val WAVE_WAND_RADIUS = 50

/**
 * Sets every cell to its resting voltage and recovery. The rest point is where the voltage and recovery
 * nullclines cross, found by Newton's method on the cubic.
 */
internal fun restSheet(network: Network) {
    network.freeNeurons.forEach { neuron ->
        val rule = neuron.updateRule as? FitzhughNagumo ?: return@forEach
        fun recovery(v: Double) = (rule.b * v + 0.7) / rule.c
        var v = -1.0
        repeat(50) {
            val f = v - v * v * v / 3 - recovery(v) + rule.getiBg()
            val df = 1 - v * v - rule.b / rule.c
            v -= f / df
        }
        neuron.activation = v
        (neuron.dataHolder as FitzHughData).w = recovery(v)
        neuron.clearInput()
    }
}

private suspend fun SimulationScope.setUpTravelingWaves(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val network = networkComponent.network
    val junctions = network.getModels<GapJunction>()

    withGui {
        val networkPanel = getNetworkPanel(networkComponent)
        networkPanel.wandEventHandler.radiusOverride = WAVE_WAND_RADIUS
        val controlPanel = createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addComponent(wandToggleButton(networkPanel, "Paint",
                "Turn on the wand to kick cells by dragging over them."))
            addSlider("Conductance", 0.0, WAVE_MAX_CONDUCTANCE,
                junctions.firstOrNull()?.conductance ?: WAVE_INITIAL_CONDUCTANCE, 0.1,
                toolTip = "Conductance of every gap junction. At 0 the cells are uncoupled.") { g ->
                junctions.forEach { it.conductance = g }
            }
            addButton("Reset") { restSheet(network) }.apply { toolTipText = "Return every cell to rest." }
        }.awaitLayout()
        place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, 860, 860)
    }
}
