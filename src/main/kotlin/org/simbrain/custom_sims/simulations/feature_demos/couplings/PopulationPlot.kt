/**
 * The fourth coupling demo: plotting a whole population as one line. A spiking neuron array is driven by one stimulus
 * neuron through Broadcast, and its mean membrane potential is plotted through Mean, beside a raster of the same
 * neurons, so no readout neuron is needed. The network is the Izhikevich (2003) array from IzhikevichNetworkBuilders.kt,
 * at a smaller size.
 */
package org.simbrain.custom_sims.simulations.feature_demos.couplings

import org.simbrain.custom_sims.*
import org.simbrain.custom_sims.simulations.neuroscience.IZHIKEVICH_CONNECTION_PROBABILITY
import org.simbrain.custom_sims.simulations.neuroscience.IZHIKEVICH_TIME_STEP
import org.simbrain.custom_sims.simulations.neuroscience.izhikevichArray
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.addCoupling
import org.simbrain.plot.rasterchart.RasterPlotComponent
import org.simbrain.plot.timeseries.TimeSeriesPlotComponent
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.couplings.BroadcastOperation
import org.simbrain.workspace.couplings.MeanOperation
import smile.math.matrix.Matrix
import kotlin.random.Random

val populationPlot = newSim("coupling_population_plot") {
    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Spiking population")
    val network = networkComponent.network
    network.timeStep = IZHIKEVICH_TIME_STEP

    val stimulus = Neuron().apply {
        label = STIMULUS
        clamped = true
        location = point(0, -160)
    }
    network.addNetworkModel(stimulus, usePlacementManager = false)
    val (population, weights) = izhikevichArray(POPULATION_SIZE, IZHIKEVICH_CONNECTION_PROBABILITY, Random(SEED))
    population.location = point(0, 0)
    population.gridMode = true
    network.addNetworkModels(population, weights, usePlacementManager = false)

    val raster = addRasterPlot(RASTER)
    val plot = addTimeSeriesComponent(PLOT, MEAN_POTENTIAL)

    with(couplingManager) {
        network.addCoupling(
            stimulus.getProducer(stimulus::activation),
            population.consumers.first { it.method.name == "addInputs" && it.type != Matrix::class.java },
            BroadcastOperation(POPULATION_SIZE)
        )
        val series = plot.model.timeSeriesList[0]
        population.getProducer(population::activationArray) via MeanOperation() couple
                series.getConsumer(series::setValue)
        population.getProducer(population::spikes) couple raster.model.rasterConsumerList[0].getConsumer("setValues")
    }

    setUpPopulationPlot(workspace)

    addSidebarInfo(
        """
        # Plotting a population

        A neuron group or array can have hundreds of neurons, too many to plot one by one. A
        [coupling](https://docs.simbrain.net/docs/workspace/couplings.html) with the `Mean` transform plots the
        whole population as one line, without adding a readout neuron to the network.

        Here a population of $POPULATION_SIZE spiking neurons is shown two ways. `$RASTER` has one row per neuron
        and a dot for each spike. `$PLOT` is a single coupling from the same neurons, through `Mean`, so it shows
        their average membrane potential. That average is a rough analog of the local field potential recorded
        from real brain tissue.

        The arrow in the network is a second coupling, from `$STIMULUS` into the population through `Broadcast`,
        which copies one value to every neuron. So one neuron drives the whole population, and one line reads it out.

        # Simulation Details

        The neurons use the Izhikevich (2003) model with random recurrent connections, the network of
        `Simulations > Neuroscience > Networks > Izhikevich network (array)` at a smaller size. Each neuron also
        gets its own noise current, so it fires now and then even with no stimulus. Membrane potentials are in
        millivolts and rest near −70.

        The couplings to the plots are not drawn, since the plots are outside the network. To see them, open
        `View > Open coupling manager...`.

        ## Control Panel Settings

        - `$STIMULUS`: The value of the `$STIMULUS` neuron, added as input current to every neuron in the
          population.

        # Activities

        ## Activity: One line for many neurons
        1. Press play.
            - The raster shows sparse, irregular spikes, and the line stays near −70.
        2. Raise `$STIMULUS` to 10.
            - The raster fills with spikes, and the line rises a few millivolts and becomes ragged as more neurons
              fire at once.
        3. Lower `$STIMULUS` to 0.
            - Both go back to the resting state.

        ## Explore further
        - In the coupling manager, change the plot coupling's `Mean` to `Max`, which plots the most depolarized
          neuron at each moment instead.

        # References

        Izhikevich, E. M. (2003). [_Simple model of spiking neurons_](https://doi.org/10.1109/TNN.2003.820440).
        IEEE Transactions on Neural Networks, 14(6), 1569–1572.
        """.trimIndent(),
        width = 320
    )
}.registerReopenFunction { workspace -> setUpPopulationPlot(workspace) }

private const val POPULATION_SIZE = 200
private const val SEED = 7L
private const val MAX_STIMULUS = 15.0
private const val STIMULUS = "Stimulus"
private const val RASTER = "Spikes"
private const val PLOT = "Mean membrane potential"
private const val MEAN_POTENTIAL = "Mean potential (mV)"

private suspend fun SimulationScope.setUpPopulationPlot(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val network = networkComponent.network
    val stimulus = network.getModels<Neuron>().first { it.label == STIMULUS }
    val raster = workspace.componentList.filterIsInstance<RasterPlotComponent>().first()
    val plot = workspace.componentList.filterIsInstance<TimeSeriesPlotComponent>().first()

    withGui {
        createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addSlider(STIMULUS, 0.0, MAX_STIMULUS, stimulus.activation, 1.0,
                toolTip = "Input current added to every neuron in the population. Takes effect while the simulation runs.") {
                stimulus.activation = it
            }
        }.awaitLayout().also { controlPanel ->
            val left = controlPanel.rightEdgeWithGap()
            val networkWidth = 460
            place(networkComponent, left, SIM_WINDOW_GAP, networkWidth, 440)
            place(raster, left + networkWidth + SIM_WINDOW_GAP, SIM_WINDOW_GAP, 520, 330)
            place(plot, left + networkWidth + SIM_WINDOW_GAP, SIM_WINDOW_GAP + 330 + SIM_WINDOW_GAP, 520, 300)
        }
    }
}
