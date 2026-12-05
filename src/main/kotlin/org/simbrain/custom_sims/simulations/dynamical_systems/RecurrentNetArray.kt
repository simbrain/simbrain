package org.simbrain.custom_sims.simulations.dynamical_systems

import org.simbrain.custom_sims.*
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.WeightMatrix
import org.simbrain.util.place
import org.simbrain.util.setSpectralRadius
import org.simbrain.util.showNumericInputDialog

/**
 * Create with an array-based recurrent network
 */
val recurrentNetArrayBased = newSim {

    val numNeurons = showNumericInputDialog("Size of neuron array:", 100) ?:return@newSim

    // Basic setup
    workspace.clearWorkspace()
    val networkComponent = addNetworkComponent("Network")
    val network = networkComponent.network
    val neuronArray = NeuronArray(numNeurons)
    val weightMatrix = WeightMatrix(neuronArray, neuronArray)
    weightMatrix.randomize()
    weightMatrix.weights.setSpectralRadius(.99) // for nicer dynamics
    network.addNetworkModelsAsync(listOf(neuronArray, weightMatrix))

    val projectionPlot = addProjectionPlot("Projection plot").apply {
        projector.tolerance = .01
    }
    withGui {
        place(networkComponent, SIM_WINDOW_GAP, SIM_WINDOW_GAP, 500, 500)
        place(projectionPlot, SIM_WINDOW_GAP + 500 + SIM_WINDOW_GAP, SIM_WINDOW_GAP, 500, 500)
    }

    // Couple the neuron array to the projection plot
    with(couplingManager) {
        neuronArray couple projectionPlot
    }

    addSidebarInfo(
        """
            # Recurrent Network (Array Version)
            
            A neuron array linked to itself by a weight matrix. This simulation is used to study simple recurrent dynamics.   

            # Simulation Details

            The basic thing you do in this simulation is press `Run` in the desktop window and watch dynamics unfold.
             
            # Activities

            ## Activity: Study the dynamics
            
            Basic method to study dynamics in this model:
            
            - Randomize the neuron array by clicking on it and pressing `r`. This sets a new initial condition for the dynamics.
            - Randomize the weight matrix by clicking on it and pressing `r` to randomize. This creates a new dynamical system.
            - At any time you can press the `Clear` button (the eraser) in the projection plot to start over with your plot.
            - You can press the `clamp` button in the plot, assuming PCA, to _freeze_ the current projection pattern.

            ## Explore further
            
            - Right click on the weight matrix and view the eigenvalues and associate its behavior with the dominant eigenvalue.
            - Right click on the weight matrix and set the spectral radius. Values a little below `1` can produce interesting dynamics.
            - Double click on the neuron array and change the update rule, and see how this impacts the dynamics. 
            - Changing the type of projection, for example changing it to `Sammon` and pressing `Run` to see an alternative way of projecting data.
            
            # Credits
            
            [Jeff Yoshimi](https://jeffyoshimi.net/index.html)
        
        """.trimIndent()
    )


}
