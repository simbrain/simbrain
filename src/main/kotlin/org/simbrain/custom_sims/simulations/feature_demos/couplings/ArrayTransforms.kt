/**
 * The third coupling demo: transforms between arrays and single numbers. A neuron group is summarized by Mean, Sum,
 * Max, and Element, and rescaled by Normalize, and a single neuron is spread across a group by Broadcast. The
 * couplings are network couplings, so the network draws and saves them.
 */
package org.simbrain.custom_sims.simulations.feature_demos.couplings

import org.simbrain.custom_sims.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.addCoupling
import org.simbrain.network.core.addNeuronCollection
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.couplings.*
import kotlin.random.Random

val arrayTransforms = newSim("coupling_array_transforms") {
    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Array transforms")
    val network = networkComponent.network

    fun clampedNeuron(x: Int, y: Int, name: String? = null) = Neuron().apply {
        label = name
        clamped = true
        location = point(x, y)
    }

    suspend fun group(name: String, x: Int, y: Int) = network.addNeuronCollection(ARRAY_SIZE) { clamped = true }.apply {
        label = name
        location = point(x, y)
    }

    val inputArray = group(INPUT_ARRAY, 0, 200)
    inputArray.activationArray = INITIAL_PATTERN
    val summaries = listOf(0, 100, 200, 300).map { clampedNeuron(OUTPUT_X, it) }
    network.addNetworkModels(summaries, usePlacementManager = false)
    val normalized = group("Normalized", OUTPUT_X, 420)

    val input = clampedNeuron(0, 580, INPUT).also { network.addNetworkModel(it, usePlacementManager = false) }
    val broadcast = group("Broadcast", OUTPUT_X, 580)

    with(couplingManager) {
        val array = inputArray.getProducer(inputArray::activationArray)
        listOf(MeanOperation(), SumOperation(), MaxOperation(), ElementOperation(2)).zip(summaries)
            .forEach { (transform, output) -> network.addCoupling(array, output.getConsumer(output::activation), transform) }
        network.addCoupling(array, normalized.getConsumer(normalized::setActivations), NormalizeOperation())
        network.addCoupling(
            input.getProducer(input::activation), broadcast.getConsumer(broadcast::setActivations),
            ScaleOperation(2.0), BroadcastOperation(ARRAY_SIZE)
        )
    }

    workspace.iterateSuspend(1)
    setUpArrayTransforms(workspace)

    addSidebarInfo(
        """
        # Array transforms

        Many things in a workspace produce or take a whole array of numbers: a neuron group's activations, a row
        of a table, the readings of a sensor. Some
        [transforms](https://docs.simbrain.net/docs/workspace/transforms.html) convert between an
        array and a single number, so an array can drive one neuron, or one value can drive a whole group.

        Each arrow is one coupling, labeled with its transforms.

        Unlike most simulations, the controls here run one update each time you use them, so you do not need to
        press play to see their effect.

        # Simulation Details

        - `Mean`, `Sum`, and `Max` summarize the whole array as one number.
        - `Element [2]` picks one entry. Entries are counted from 0, so this is the middle neuron of five.
        - `Normalize` keeps an array an array, but scales it so its largest magnitude is 1.
        - `Broadcast ×5` copies one number into an array of five. Here it comes after `Scale ×2`, so the group
          gets twice `Input`. The order matters: `Scale` takes a single number, so it has to come before
          `Broadcast`, not after.

        ## Control Panel Settings

        - `Randomize input array`: Sets `Input array` to random values between −1 and 1 and runs one update.
        - `Input`: Sets `Input`, which is scaled and broadcast to the bottom group, and runs one update.

        # Activities

        ## Activity: Arrays and numbers
        1. Press `Randomize input array` a few times.
            - The four single neurons summarize the array: its mean, sum, largest value, and middle entry.
            - `Normalized` shows the same pattern as `Input array`, stretched or shrunk so its largest entry is
              1 or −1.
        2. Move the `Input` slider.
            - Every neuron in `Broadcast` takes twice the value of `Input`.

        ## Explore further
        - Select a neuron in `Input array`, use the up and down arrow keys to change it, and press `Iterate workspace` (the step button) on the
          toolbar.
        - Double-click the `Mean` label, press `Edit transforms...`, and add `Scale` before `Mean`. The editor
          marks the chain as broken, because `Scale` takes a single number but `Input array` produces an array.
        """.trimIndent(),
        width = 320
    )
}.registerReopenFunction { workspace -> setUpArrayTransforms(workspace) }

private const val ARRAY_SIZE = 5
private const val OUTPUT_X = 420
private const val INPUT = "Input"
private const val INPUT_ARRAY = "Input array"
private val INITIAL_PATTERN = doubleArrayOf(0.2, -0.5, 0.3, 0.1, 0.4)

private suspend fun SimulationScope.setUpArrayTransforms(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val network = networkComponent.network
    val input = network.getModels<Neuron>().first { it.label == INPUT }
    val inputArray = network.getModels<NeuronCollection>().first { it.label == INPUT_ARRAY }

    withGui {
        createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addButton("Randomize input array") {
                inputArray.activationArray = DoubleArray(ARRAY_SIZE) { Random.nextDouble(-1.0, 1.0) }
                workspace.updateIfStopped()
            }.apply { toolTipText = "Set the input array to random values between −1 and 1 and run one update." }
            addSlider(INPUT, -1.0, 1.0, input.activation, 0.1, toolTip = "Value of the Input neuron. Moving it runs one update.") {
                input.activation = it
                workspace.updateIfStopped()
            }
        }.awaitLayout().also { controlPanel ->
            place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, 640, 660)
        }
    }
}
