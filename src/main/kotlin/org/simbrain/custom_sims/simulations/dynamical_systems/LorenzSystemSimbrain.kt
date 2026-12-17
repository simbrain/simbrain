package org.simbrain.custom_sims.simulations.dynamical_systems

import org.simbrain.custom_sims.*
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.addNeuron
import org.simbrain.network.core.addSynapseAsync
import org.simbrain.network.core.getSynapse
import org.simbrain.network.layouts.GridLayout
import org.simbrain.network.updaterules.DecayRule
import org.simbrain.network.updaterules.ProductRule
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.util.projection.DecayColoringManager
import org.simbrain.util.projection.PCAProjection

/**
 * Pure Simbrain implementation of the Lorenz System using only network components.
 *
 * This version implements the Lorenz equations using product rules and linear rules
 * with weighted connections, without any custom update actions. It serves as a validation
 * of the hand-coded version and demonstrates how complex dynamical systems can be
 * implemented using standard neural network components.
 *
 * The Lorenz equations:
 * dx/dt = σ(y - x)
 * dy/dt = x(ρ - z) - y
 * dz/dt = xy - βz
 */
val lorenzSystemSimbrain = newSim {

    workspace.clearWorkspace()
    val networkComponent = addNetworkComponent("Lorenz system (pure Simbrain)")
    val network = networkComponent.network

    // Set smaller time step for numerical stability
    network.timeStep = 0.01

    // Lorenz parameters (standard values for chaotic behavior)
    var sigma = 10.0
    var rho = 28.0
    var beta = 8.0 / 3.0

    // Create the three main state variable neurons (x, y, z)
    // Using DecayRule which does: activation += input (perfect for Euler integration!)
    val xNeuron = network.addNeuron {
        label = "x"
        updateRule = DecayRule().apply {
            baseLine = 0.0
            decayFraction = 0.0  // No decay - we handle it via synaptic weights
        }
        activation = 1.0
        upperBound = 100.0
        lowerBound = -100.0
    }

    val yNeuron = network.addNeuron {
        label = "y"
        updateRule = DecayRule().apply {
            baseLine = 0.0
            decayFraction = 0.0
        }
        activation = 1.0
        upperBound = 100.0
        lowerBound = -100.0
    }

    val zNeuron = network.addNeuron {
        label = "z"
        updateRule = DecayRule().apply {
            baseLine = 0.0
            decayFraction = 0.0
        }
        activation = 1.0
        upperBound = 100.0
        lowerBound = -100.0
    }

    // Create product neurons for nonlinear terms
    // xy product for dz/dt
    val xyProduct = network.addNeuron {
        label = "xy"
        updateRule = ProductRule().apply {
            useWeights = false
        }
        location = point(150.0, 200.0)
    }

    // xz product for dy/dt (x(ρ - z) = xρ - xz)
    val xzProduct = network.addNeuron {
        label = "xz"
        updateRule = ProductRule().apply {
            useWeights = false
        }
        location = point(250.0, 200.0)
    }

    // Create neuron collection for the state variables
    val lorenzNeurons = NeuronCollection(listOf(xNeuron, yNeuron, zNeuron))
    lorenzNeurons.apply {
        label = "Lorenz variables"
        layout(GridLayout())
        location = point(50.0, 50.0)
    }
    network.addNetworkModel(lorenzNeurons)

    // Build the network structure implementing the Lorenz derivatives
    // DecayRule does: activation += input, so we just need to provide dx/dt * timeStep as input
    // The timeStep is factored into the weights

    // dx/dt = σ(y - x)
    // Input to x should be: σ(y - x) * dt = σy*dt - σx*dt
    network.addSynapseAsync(yNeuron, xNeuron).apply {
        strength = sigma * network.timeStep
    }
    network.addSynapseAsync(xNeuron, xNeuron).apply {
        strength = -sigma * network.timeStep
    }

    // dy/dt = x(ρ - z) - y = xρ - xz - y
    // Input to y should be: (xρ - xz - y) * dt = xρ*dt - xz*dt - y*dt
    network.addSynapseAsync(xNeuron, yNeuron).apply {
        strength = rho * network.timeStep
    }
    network.addSynapseAsync(yNeuron, yNeuron).apply {
        strength = -network.timeStep
    }

    // Connect to xz product
    network.addSynapseAsync(xNeuron, xzProduct)
    network.addSynapseAsync(zNeuron, xzProduct)
    network.addSynapseAsync(xzProduct, yNeuron).apply {
        strength = -network.timeStep
    }

    // dz/dt = xy - βz
    // Input to z should be: (xy - βz) * dt = xy*dt - βz*dt
    network.addSynapseAsync(zNeuron, zNeuron).apply {
        strength = -beta * network.timeStep
    }

    // Connect to xy product
    network.addSynapseAsync(xNeuron, xyProduct)
    network.addSynapseAsync(yNeuron, xyProduct)
    network.addSynapseAsync(xyProduct, zNeuron).apply {
        strength = network.timeStep
    }

    // Add projection plot to visualize the attractor
    val projectionPlot = addProjectionPlot("Lorenz attractor (Simbrain)")
    projectionPlot.projector.tolerance = 0.1
    projectionPlot.projector.projectionMethod = PCAProjection()
    projectionPlot.projector.coloringManager = DecayColoringManager()

    // Couple the neuron collection to the projection plot
    with(couplingManager) {
        lorenzNeurons couple projectionPlot
    }


    // Helper function to update synaptic weights when parameters change
    fun updateWeights() {
        // Update dx/dt weights: dx/dt = σ(y - x)
        getSynapse(yNeuron, xNeuron)?.strength = sigma * network.timeStep
        getSynapse(xNeuron, xNeuron)?.strength = -sigma * network.timeStep

        // Update dy/dt weights: dy/dt = xρ - xz - y
        getSynapse(xNeuron, yNeuron)?.strength = rho * network.timeStep
        getSynapse(yNeuron, yNeuron)?.strength = -network.timeStep

        // Update dz/dt weights: dz/dt = xy - βz
        getSynapse(zNeuron, zNeuron)?.strength = -beta * network.timeStep
    }

    withGui {
        // Control panel for changing parameters
        val controlPanel = createControlPanel("Lorenz parameters", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {

            addButton("Reset to initial conditions") {
                xNeuron.activation = 1.0
                yNeuron.activation = 1.0
                zNeuron.activation = 1.0
            }.apply {
                toolTipText = "Set x, y, and z back to 1 so the trajectory restarts from the same point."
            }

            addSeparator()
            addLabel("<html><b>Parameter presets</b></html>")

            addButton("Chaotic (standard)") {
                sigma = 10.0
                rho = 28.0
                beta = 8.0 / 3.0
                updateWeights()
            }.apply {
                toolTipText = "Set σ = 10, ρ = 28, β = 8/3, Lorenz's classic chaotic attractor."
            }

            addButton("Stable - converge to origin") {
                sigma = 10.0
                rho = 0.5
                beta = 8.0 / 3.0
                updateWeights()
            }.apply {
                toolTipText = "Set ρ = 0.5 (below 1), so every trajectory settles at the origin."
            }

            addButton("Stable - fixed points") {
                sigma = 10.0
                rho = 10.0
                beta = 8.0 / 3.0
                updateWeights()
            }.apply {
                toolTipText = "Set ρ = 10, so trajectories settle at one of two fixed points."
            }

            addButton("Pre-chaotic (complex)") {
                sigma = 10.0
                rho = 24.5
                beta = 8.0 / 3.0
                updateWeights()
            }.apply {
                toolTipText = "Set ρ = 24.5, just below the onset of chaos, giving long transient spirals."
            }

            addSeparator()
            addLabel("<html><b>Custom parameters</b></html>")

            // TODO: The fields start at ρ = 15 although the system starts at ρ = 28, and the presets do not update
            //  them, so the fields often do not show the parameters in use.
            val sigmaField = addTextField(
                "σ (sigma)", "10.0",
                toolTip = "Rate at which x moves toward y. Press Apply custom parameters to use it."
            )
            val rhoField = addTextField(
                "ρ (rho)", "15.0",
                toolTip = "Main control parameter; chaos appears above about 24.74. Press Apply custom parameters to use it."
            )
            val betaField = addTextField(
                "β (beta)", "2.6667",
                toolTip = "Damping rate of z. Press Apply custom parameters to use it."
            )

            addButton("Apply custom parameters") {
                sigma = sigmaField.text.toDoubleOrNull() ?: sigma
                rho = rhoField.text.toDoubleOrNull() ?: rho
                beta = betaField.text.toDoubleOrNull() ?: beta

                sigmaField.text = sigma.toString()
                rhoField.text = rho.toString()
                betaField.text = beta.toString()

                updateWeights()
            }.apply {
                toolTipText = "Apply the σ, ρ, and β values entered above and update the network weights."
            }
        }.awaitLayout()
        place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, 386, 493)
        place(projectionPlot, controlPanel.rightEdgeWithGap() + 386 + SIM_WINDOW_GAP, SIM_WINDOW_GAP, 519, 485)
    }


    addSidebarInfo(
        """
        # Lorenz System (Pure Simbrain Implementation)

        A pure Simbrain implementation of the Lorenz attractor using only standard network components—no custom update actions. This demonstrates how complex dynamical systems can be built using decay rules (which do Euler integration), product rules (for nonlinear terms), and weighted connections.

        # Simulation Details

        The Lorenz equations are:

        - `dx/dt = σ(y - x)`
        - `dy/dt = x(ρ - z) - y`
        - `dz/dt = xy - βz`

        ## How It Works

        The key implementation idea is using `DecayRule` with `decayFraction = 0`, which does:
        ```
        activation += input
        ```

        This is Euler integration. Weighted inputs provide `dx/dt * timeStep`, `dy/dt * timeStep`, and `dz/dt * timeStep`, and product neurons compute nonlinear terms like `xy` and `xz`.

        For example, for `dx/dt = σ(y - x)`:
        - `y→x` connection has weight `σ*dt` (contributes +`σy*dt` to input)
        - `x→x` connection has weight `-σ*dt` (contributes -`σx*dt` to input)
        - DecayRule computes: `x += (σy*dt - σx*dt) = x + σ(y - x)*dt` ✓

        The update rule handles integration, and synaptic weights encode the derivative coefficients.

        # Activities

        ## Activity 1: Explore different regimes

        Press `Run` to start the simulation. The behavior is identical to the hand-coded version; this validates that both implementations produce the same Lorenz attractor.

        Use the preset buttons to explore different dynamical behaviors:

        1. Click `Chaotic (standard)` and run the simulation. The butterfly attractor emerges in the projection plot.

        2. Try `Stable - converge to origin` to see trajectories collapse toward zero.

        3. Explore `Stable - fixed points` to observe convergence to steady states.

        4. Test `Pre-chaotic (complex)` for transitional behavior near the chaos threshold.

        ## Activity 2: Compare with the hand-coded version

        1. Click `Chaotic (standard)`, then `Reset to initial conditions`, and run the simulation. Note the shape of the trajectory in the projection plot.

        2. Open the standard [Lorenz attractor](<sim:Lorenz attractor>) simulation, which takes the place of this one.

        3. Do the same there. The trajectories should match, validating this pure Simbrain approach.

        ## Activity 3: Inspect the implementation

        This implementation exposes the underlying network structure:

        - Right-click neurons to see their update rules (Linear or Product)
        - Click on synapses to view weights (which encode `σ`, `ρ`, `β` scaled by time step)
        - Observe how product neurons compute nonlinear terms
        - Watch the network update to see how derivatives flow through connections

        ## Activity 4: Modify parameters

        When you change parameters using the control panel:

        1. Select a preset or enter custom values
        2. Click `Apply custom parameters`
        3. The synaptic weights update automatically to reflect new parameter values
        4. Right-click the projection plot and `Clear data`
        5. Run to see the new dynamics

        # References

        Lorenz, E. N. (1963). [_Deterministic nonperiodic flow_](https://doi.org/10.1175/1520-0469(1963)020<0130:DNF>2.0.CO;2). _Journal of the Atmospheric Sciences_, _20_(2), 130-141.

        # Credits

        [Jeff Yoshimi](https://jeffyoshimi.net/index.html)
        
        """.trimIndent()
    )

    network.events.zoomToFitPage.fire()
}
