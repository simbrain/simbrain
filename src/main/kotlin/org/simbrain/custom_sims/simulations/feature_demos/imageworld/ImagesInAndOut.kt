/**
 * Image World as both input and output. An album of drawings feeds a neuron array; a second array computes the
 * negative of the first; and that array writes its activations into a second Image World, which displays them as an
 * image and can record them as album frames.
 */
package org.simbrain.custom_sims.simulations.feature_demos.imageworld

import org.simbrain.custom_sims.*
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.WeightMatrix
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.util.toGrayScaleImage
import org.simbrain.world.imageworld.filters.GrayscaleOperation
import org.simbrain.world.imageworld.filters.ResizeOperation
import smile.math.matrix.Matrix
import kotlin.math.abs
import kotlin.math.hypot

val imagesInAndOut = newSim {

    workspace.clearWorkspace()

    val inputWorldComponent = addImageWorld("Input images")
    val inputWorld = inputWorldComponent.world.apply {
        resetImageAlbum(SIZE, SIZE)
        drawings.forEach { imageAlbum.addImage(it.toGrayScaleImage(SIZE, SIZE)) }
        // Remove the blank image the album starts with
        imageAlbum.setFrame(0)
        imageAlbum.deleteCurrentImage()
        imagePipelineCollection.addPipeline(PIPELINE) {
            addOperation(ResizeOperation(SIZE, SIZE))
            addOperation(GrayscaleOperation())
        }
        setCurrentPipeline(PIPELINE)
    }

    val networkComponent = addNetworkComponent("Network")
    val network = networkComponent.network
    val input = NeuronArray(SIZE * SIZE).apply {
        label = "Input"
        gridMode = true
        isClamped = true
        location = point(0, 0)
    }
    val negative = NeuronArray(SIZE * SIZE).apply {
        label = "Negative"
        gridMode = true
        biases = Matrix.column(DoubleArray(SIZE * SIZE) { 1.0 })
        location = point(0, -250)
    }
    // Each Negative neuron gets −1 times its Input neuron plus a bias of 1, so its activation is 1 − input
    val weights = WeightMatrix(input, negative).apply {
        diagonalize()
        repeat(SIZE * SIZE) { weights[it, it] = -1.0 }
    }
    network.addNetworkModels(listOf(input, negative, weights), usePlacementManager = false)

    val outputWorldComponent = addImageWorld("Output image")
    val outputWorld = outputWorldComponent.world.apply { resetImageAlbum(SIZE, SIZE) }

    with(couplingManager) {
        val pipeline = inputWorld.currentPipeline
        pipeline.getProducer(pipeline::brightness) couple input.getConsumer(input::activationArray)
        negative.getProducer(negative::activationArray) couple
                outputWorld.imageAlbum.getConsumer(outputWorld.imageAlbum::setBrightness)
    }

    withGui {
        place(inputWorldComponent, SIM_WINDOW_GAP, SIM_WINDOW_GAP, 360, 360)
        place(networkComponent, 360 + 2 * SIM_WINDOW_GAP, SIM_WINDOW_GAP, 300, 460)
        place(outputWorldComponent, 660 + 3 * SIM_WINDOW_GAP, SIM_WINDOW_GAP, 360, 360)
    }

    workspace.iterateSuspend(2)

    addSidebarInfo(
        """
        # Images in and out

        An [Image World](https://docs.simbrain.net/docs/worlds/imageworld.html) can be a source of input for a
        network, and it can also display a network's output.

        Here `Input images` holds an album of four drawings. The current one is coupled to the `Input` array. The
        `Negative` array computes the negative of `Input`, and its activations are coupled to `Output image`,
        which draws them as an image.

        # Simulation Details

        - `Input images` → `Input`: the brightness of each pixel sets one neuron, from 0 (black) to 1 (white).
        - `Input` → `Negative`: each `Negative` neuron receives −1 times its `Input` neuron and has a bias of 1, so
          its activation is 1 minus the input. Black becomes white and white becomes black.
        - `Negative` → `Output image`: each activation sets the brightness of one pixel.

        The output image is one update behind the input, since couplings run before the network updates.

        # Activities

        ## Activity 1: Step through the album
        1. Press `Run`.
        2. In `Input images`, press `Next image` on the bottom toolbar (or press `D` with the window selected).
            - `Input` shows the new drawing, and `Output image` shows its negative.

        ## Activity 2: Draw an input
        1. With the simulation running, draw on `Input images` with the mouse.
            - The network and the output image follow your strokes as you draw.

        ## Activity 3: Record the output
        1. In `Output image`, press `Take snapshot` (the camera) on the bottom toolbar.
            - The current output is added to that window's album as a new image.
        2. Show another drawing in `Input images`, then take another snapshot.
        3. Use `Previous image` and `Next image` in `Output image` to step through what you recorded. The first
          image in the album is the live one that the network keeps writing to.

        ## Explore further
        - In the coupling manager, couple `Input` to the `Red` consumer of `Output image` and `Negative` to its
          `Green` consumer, to see both arrays in one color image.
        """.trimIndent()
    )
}

private const val SIZE = 20
private const val PIPELINE = "Gray 20x20"

/**
 * A square outline, a filled circle, a cross, and a diagonal line, each [SIZE]×[SIZE] with 1 for white.
 */
private val drawings: List<DoubleArray> = listOf(
    { x: Int, y: Int -> (x in 4..15 && y in 4..15) && (x == 4 || x == 15 || y == 4 || y == 15) },
    { x: Int, y: Int -> hypot(x - 9.5, y - 9.5) < 6 },
    { x: Int, y: Int -> x in 9..10 || y in 9..10 },
    { x: Int, y: Int -> abs(x - y) <= 1 },
).map { inside -> DoubleArray(SIZE * SIZE) { if (inside(it % SIZE, it / SIZE)) 1.0 else 0.0 } }
