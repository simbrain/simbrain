package org.simbrain.custom_sims.simulations.dynamical_systems

import org.simbrain.custom_sims.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.connections.Sparse
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.addNeuronCollection
import org.simbrain.network.core.connect
import org.simbrain.network.core.getModelById
import org.simbrain.network.layouts.GridLayout
import org.simbrain.network.updaterules.NakaRushtonRule
import org.simbrain.plot.projection.ProjectionComponent
import org.simbrain.plot.projection.ProjectionDesktopComponent
import org.simbrain.util.place
import org.simbrain.util.projection.PCAProjection
import org.simbrain.util.showNumericInputDialog
import org.simbrain.util.stats.distributions.UniformRealDistribution
import org.simbrain.workspace.Workspace

/**
 * Create with a recurrent neuron collection and a projection with a control panel to
 */
val recurrentProjection = newSim("recurrent_projection") {

    val numNeurons = showNumericInputDialog("Number of neurons:", 49)?:return@newSim

    // Basic setup
    workspace.clearWorkspace()
    val networkComponent = addNetworkComponent("Network")
    val network = networkComponent.network

    // Add a self-connected neuron array to the network
    val recurrentNet = network.addNeuronCollection(numNeurons) {
        upperBound = 100.0
        updateRule = NakaRushtonRule()
    }
    recurrentNet.label = "Network"
    recurrentNet.layout(GridLayout())
    network.addNetworkModel(recurrentNet)
    val wts = network.connect(recurrentNet.neuronList, recurrentNet.neuronList, Sparse().apply {
            connectionDensity = .15
        })

    randomizeActivations(recurrentNet)

    // Location of the projection in the desktop
    val projectionPlot = addProjectionPlot("Activations")
    projectionPlot.projector.tolerance = .1
    projectionPlot.projector.projectionMethod = PCAProjection()

    // Couple the neuron array to the projection plot
    with(couplingManager) {
        recurrentNet couple projectionPlot
    }

    withGui {
        place(networkComponent, SIM_WINDOW_GAP, SIM_WINDOW_GAP, 600, 600)
        place(projectionPlot, SIM_WINDOW_GAP + 600 + SIM_WINDOW_GAP, SIM_WINDOW_GAP, 600, 600)
    }

    setUpRecurrentSim(workspace)

    addSidebarInfo(
        """
            # Exploring Attractors in a Recurrent Neural Network
            
            This simulation lets you explore how different recurrent neural networks evolve over time, forming patterns such as fixed points, limit cycles, or chaotic trajectories. 
            
            The system consists of a fully recurrent neuron population with randomly initialized connections. A **projection plot** visualizes the evolution of the network in a reduced 2D space using **Principal 
            Component Analysis (PCA)**, making it easier to see the underlying dynamics.
            
            # Simulation Details
            
            Key terms to note:
            
            - **Fixed Point**: A stable state the system settles into over time.
            - **Limit Cycle**: A repeating, periodic trajectory in activation space.
            - **Chaos**: Irregular, sensitive dynamics that never repeat and are hard to predict.
            - **Projection Plot (PCA)**: A dimensionality-reduced visualization of the network's activity over time.
            
            To begin, just click `Run` in Simbrain's main toolbar. Everything else is handled through the custom control panel.
            
            # Activities

            ## Activity: Explore attractors
            
            1. Start the simulation:
               - Press `Run` in the Simbrain toolbar to begin updating the network.
            
            2. Randomize Activations:
               - Click `Randomize activations` to set random starting values for all neurons.
               - Observe the evolving trajectory in the projection plot.
               - Try this multiple times to explore different outcomes.
            
            3. Clear plot
               - When the trajectory slows down or stabilizes, click `Clear plot` to reset the display.
            
            4. Randomize weights
               - Click `Randomize weights` to create a new network with fresh, randomized connections.
               - This changes the system's dynamics—try again with randomized activations to see what new behavior emerges.

            ## Explore further
            
            - Speed Up the Simulation
              - Click inside the Network window and press the `5` key to toggle weight visibility off.
              - This reduces rendering load and makes the simulation run faster.
            
            - Explore Different System Sizes
              - When the simulation starts, you’ll be prompted to enter the number of neurons.
              - Try different values to see how system size affects dynamics.
            
            - Types of Behavior to Look For
              - Fixed points: Trajectory settles into a single location.
              - Limit cycles: Loops or rings in the projection plot.
              - Chaos: Irregular paths, often with sudden changes and no repeating pattern.
            
            You can experiment by repeatedly clicking the buttons in different sequences, observing the resulting behavior, 
            and thinking about how initial conditions and connection patterns shape neural dynamics.
            
            # Credits
            
            [Jeff Yoshimi](https://jeffyoshimi.net/index.html)

            """.trimIndent()
    )

}.registerReopenFunction { workspace -> setUpRecurrentSim(workspace) }

fun randomizeActivations(net: NeuronCollection) {
    net.randomize(UniformRealDistribution(0.0, 100.0))
}

suspend fun SimulationScope.setUpRecurrentSim(workspace: Workspace) {

    val network = workspace.componentList.filterIsInstance<NetworkComponent>().first().network
    val projectionPlot = workspace.componentList.filterIsInstance<ProjectionComponent>().first()
    val recurrentNet = network.getModelById<NeuronCollection>("NeuronCollection_1")
    val wts = network.flatSynapseList

    withGui {
        createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP + 600 + SIM_WINDOW_GAP) {
            addButton("Randomize activations") {
                randomizeActivations(recurrentNet)
            }.apply {
                toolTipText = "Set every neuron to a random starting activation."
            }
            addButton("Randomize weights") {
                wts.forEach { it.randomize(UniformRealDistribution(-10.0, 10.0)) }
            }.apply {
                toolTipText = "Set every recurrent weight to a random value between -10 and 10, changing the network's dynamics."
            }
            addButton("Clear plot") {
                (getDesktopComponent(projectionPlot) as ProjectionDesktopComponent).clearData()
            }.apply {
                toolTipText = "Remove all points from the projection plot."
            }
        }
    }
}
