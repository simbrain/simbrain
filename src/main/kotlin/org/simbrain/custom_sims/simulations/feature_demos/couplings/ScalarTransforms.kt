/**
 * The first coupling demo: one input neuron coupled to six outputs, one transform each. Scale, Offset, and Coerce in
 * change the value; Threshold, Deadband, and On change decide whether to deliver it at all. Clamped targets hold their
 * last value when a filter blocks; the On change target is not clamped, so it shows a value only when one arrives.
 * The couplings are network couplings, so the network draws and saves them.
 */
package org.simbrain.custom_sims.simulations.feature_demos.couplings

import org.simbrain.custom_sims.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.addCoupling
import org.simbrain.network.updaterules.LinearRule
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.couplings.*

val scalarTransforms = newSim("coupling_scalar_transforms") {
    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Scalar transforms")
    val network = networkComponent.network

    fun clampedNeuron(x: Int, y: Int, name: String? = null) = Neuron().apply {
        label = name
        clamped = true
        location = point(x, y)
    }

    val input = clampedNeuron(0, 270, INPUT)
    val scaled = listOf(0, 90, 180).map { clampedNeuron(OUTPUT_X, it) }
    val filtered = listOf(360, 450).map { clampedNeuron(OUTPUT_X, it) }
    // Not clamped, and fed through addInputValue ("Add activation"), so it shows a value only on an update where one
    // arrives
    val changed = Neuron(LinearRule()).apply { location = point(OUTPUT_X, 540) }
    network.addNetworkModels(listOf(input) + scaled + filtered + changed, usePlacementManager = false)

    with(couplingManager) {
        val value = input.getProducer(input::activation)
        listOf(ScaleOperation(2.0), OffsetOperation(0.5), CoerceInOperation(0.0, 1.0)).zip(scaled)
            .forEach { (transform, output) -> network.addCoupling(value, output.getConsumer(output::activation), transform) }
        listOf(ThresholdOperation(0.5), DeadbandOperation(0.2)).zip(filtered)
            .forEach { (transform, output) -> network.addCoupling(value, output.getConsumer(output::activation), transform) }
        network.addCoupling(value, changed.getConsumer(changed::addInputValue), OnChangeOperation())
    }

    workspace.iterateSuspend(1)
    setUpScalarTransforms(workspace)

    addSidebarInfo(
        """
        # Scalar transforms

        A [coupling](https://docs.simbrain.net/docs/workspace/couplings.html) passes a value from one place in
        the workspace to another. It can also change the value on the way, using
        [transforms](https://docs.simbrain.net/docs/workspace/transforms.html).

        Here `Input` is coupled to six neurons. Each arrow is one coupling, labeled with its transform. The
        top three change the value. The bottom three are filters: they decide whether to deliver the value at all.
        Couplings between objects of one network, like these, are drawn in the network.

        Unlike most simulations, moving the `Input` slider here runs one update, so you do not need to press play
        to see its effect.

        # Simulation Details

        - `Scale ×2` multiplies the value by 2.
        - `Offset +0.5` adds 0.5.
        - `Coerce in [0, 1]` keeps the value between 0 and 1, raising anything lower to 0 and lowering anything
          higher to 1.
        - `Threshold ≥ 0.5` delivers only values of 0.5 or more.
        - `Deadband ±0.2` blocks values between −0.2 and 0.2, so small noise is not passed on.
        - `On change` delivers a value only when it differs from the last one delivered.

        When a filter blocks a value, nothing reaches the target on that update. The `Threshold` and `Deadband`
        targets are clamped, so they keep whatever value they had. They do not drop to 0. The `On change` target
        is not clamped and receives what arrives as input, which is cleared after every update. So it shows the
        value on an update where something arrives, and 0 otherwise.

        ## Control Panel Settings

        - `Input`: Sets `Input` and runs one update.

        # Activities

        ## Activity 1: Change a value
        1. Move `Input` between −1 and 1.
            - The top output is always twice `Input`, and the next one is always 0.5 more.
            - The third follows `Input` only between 0 and 1. Below 0 it stays at 0.

        ## Activity 2: Blocked values are held
        1. Move `Input` to 0.8, then slowly down to 0.2.
            - The `Threshold` output follows the input down to 0.5, then stops. Values below 0.5 are blocked, so
              the neuron keeps the last value that got through.
        2. Move the slider to 0.1, then to 0.
            - The `Deadband` output stays at 0.2, the last value large enough to get through.

        ## Activity 3: Changes only
        1. Press play on the toolbar, so the workspace updates continuously.
        2. Move the `Input` slider one step and let go.
            - The bottom neuron shows only a brief blip of the new value, on the update where it changed, then
              drops back to 0. While the input stays the same, `On change` delivers nothing.

        ## Explore further
        - Double-click a coupling's label, press `Edit transforms...`, and change its transform or add a
          second one. The label updates to match.
        """.trimIndent(),
        width = 320
    )
}.registerReopenFunction { workspace -> setUpScalarTransforms(workspace) }

private const val INPUT = "Input"
private const val OUTPUT_X = 440

private suspend fun SimulationScope.setUpScalarTransforms(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val network = networkComponent.network
    val input = network.getModels<Neuron>().first { it.label == INPUT }

    withGui {
        createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addSlider(INPUT, -1.0, 1.0, input.activation, 0.1,
                toolTip = "Value of the Input neuron. Moving it runs one update.") {
                input.activation = it
                workspace.updateIfStopped()
            }
        }.awaitLayout().also { controlPanel ->
            place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, 520, 640)
        }
    }
}
