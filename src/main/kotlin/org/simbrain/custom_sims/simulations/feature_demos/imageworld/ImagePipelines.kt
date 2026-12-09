/**
 * Image World pipelines demo: an agent's 3D view streams into an Image World, which runs four pipelines (edges,
 * vertical and horizontal Gabor filters, threshold) on the same image. Each pipeline feeds its own neuron array, so the
 * four outputs can be compared side by side while the Image World window shows whichever pipeline is selected.
 */
package org.simbrain.custom_sims.simulations.feature_demos.imageworld

import org.simbrain.custom_sims.*
import org.simbrain.network.core.NeuronArray
import org.simbrain.util.SmellSource
import org.simbrain.util.piccolo.TileMap
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.world.imageworld.filters.*
import org.simbrain.world.odorworld.behaviors.Wander
import org.simbrain.world.odorworld.entities.EntityType
import org.simbrain.world.odorworld.sensors.View3DSensor

val imagePipelines = newSim {

    workspace.clearWorkspace()

    val odorWorldComponent = addOdorWorldComponent("Odor World")
    val odorWorld = odorWorldComponent.world.apply {
        tileMap = TileMap(20, 20)
        wrapAround = false
        isObjectsBlockMovement = false
    }

    odorWorld.tileMap.layers.first().let { layer ->
        for (x in 0 until odorWorld.tileMap.width) {
            for (y in 0 until odorWorld.tileMap.height) {
                layer[x, y] = 6
            }
        }
    }

    val agent = odorWorld.addEntity(
        odorWorld.width / 2,
        odorWorld.height / 2,
        EntityType.Amy
    ).apply {
        heading = 344.0
        location = point(54, 116)
        name = "Agent"
        behavior = Wander().apply {
            maxSpeed = 1.5
        }
    }

    val view3dSensor = View3DSensor().apply {
        label = "3D view"
        fov = 90.0
        viewDistance = 450.0
        outputWidth = 100
        outputHeight = 100
        cameraWorldHeight = 16.0
        wallHeight = 2.0
        billboardSprites = true
    }
    agent.addSensor(view3dSensor)
    agent.addDefaultEffectors()

    // Landmarks give visually distinct viewpoints while navigating
    listOf(
        Triple(120, 120, EntityType.Swiss),
        Triple(430, 120, EntityType.Fish),
        Triple(120, 430, EntityType.Candle),
        Triple(360, 300, EntityType.Pansy),
        Triple(430, 430, EntityType.Poison),
    ).forEach { (x, y, type) ->
        odorWorld.addEntity(x, y, type).apply {
            if (type == EntityType.Swiss) {
                smellSource = SmellSource(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0))
            }
        }
    }

    // Selecting the agent affords that it is the one whose point of view we are taking
    agent.select()

    val imageWorldComponent = addImageWorld("Pipeline view")
    val imageWorld = imageWorldComponent.world.apply {
        resetImageAlbum(100, 100)
        // Keep only Unfiltered, which cannot be removed, so the dropdown lists just this demo's pipelines
        imagePipelineCollection.pipelines.drop(1).forEach { imagePipelineCollection.removePipeline(it) }
        imagePipelineCollection.addPipeline(EDGES) {
            addOperation(ResizeOperation(SIZE, SIZE))
            addOperation(GrayscaleOperation())
            addOperation(EdgeDetectionFilter().apply {
                method = EdgeDetectionFilter.EdgeDetectionMethod.PREWITT
                threshold = 0.25
                gaussianSigma = 1.0
            })
        }
        imagePipelineCollection.addPipeline(VERTICAL) {
            addOperation(ResizeOperation(SIZE, SIZE))
            addOperation(gabor(0.0))
        }
        imagePipelineCollection.addPipeline(HORIZONTAL) {
            addOperation(ResizeOperation(SIZE, SIZE))
            addOperation(gabor(90.0))
        }
        imagePipelineCollection.addPipeline(THRESHOLD) {
            addOperation(ResizeOperation(SIZE, SIZE))
            addOperation(ThresholdOperation(0.5))
        }
        setCurrentPipeline(EDGES)
    }

    val networkComponent = addNetworkComponent("Pipeline outputs")
    val network = networkComponent.network
    val arrays = listOf(EDGES, VERTICAL, HORIZONTAL, THRESHOLD).mapIndexed { i, name ->
        NeuronArray(SIZE * SIZE).apply {
            label = name
            gridMode = true
            isClamped = true
            location = point((i % 2) * 180, (i / 2) * 180)
        }
    }
    network.addNetworkModels(arrays, usePlacementManager = false)

    with(couplingManager) {
        createCoupling(
            view3dSensor.getProducer(view3dSensor::rgbTensorLayer),
            imageWorld.imageAlbum.getConsumer(imageWorld.imageAlbum::setRgbActivations)
        )
        arrays.forEach { array ->
            val pipeline = imageWorld.imagePipelineCollection.pipelines.first { it.name == array.label }
            pipeline.getProducer(pipeline::brightness) couple array.getConsumer(array::activationArray)
        }
    }

    withGui {
        // Odor World and the network stacked on the left; Image World on the right, as tall as both
        val side = 360
        val tall = 2 * side + SIM_WINDOW_GAP
        place(odorWorldComponent, SIM_WINDOW_GAP, SIM_WINDOW_GAP, side, side)
        place(networkComponent, SIM_WINDOW_GAP, side + 2 * SIM_WINDOW_GAP, side, side)
        place(imageWorldComponent, side + 2 * SIM_WINDOW_GAP, SIM_WINDOW_GAP, tall, tall)
    }

    workspace.iterateSuspend(2)

    addSidebarInfo(
        """
        # Image pipelines

        An [Image World](https://docs.simbrain.net/docs/worlds/imageworld.html) holds an image and any number of
        pipelines. A pipeline is a list of operations, such as resizing, filtering, or thresholding, applied to the
        image in order. Each pipeline can be coupled to a network on its own, so one image can feed several
        differently processed versions to a network at once.

        Here the agent's 3D view streams into the `Pipeline view` window. Four pipelines process it, and each is
        coupled to the neuron array of the same name in `Pipeline outputs`.

        # Simulation Details

        Every pipeline first shrinks the image to ${SIZE}×$SIZE, one pixel per neuron.

        - `Edges`: grayscale, then edge detection, so only outlines remain.
        - `Vertical lines`: a Gabor filter that responds to vertical stripes and edges.
        - `Horizontal lines`: the same Gabor filter turned 90 degrees.
        - `Threshold`: every pixel becomes black or white.

        # Activities

        ## Activity 1: Compare the pipelines
        1. Press `Run` and watch the agent wander.
            - The four arrays update together, each showing the same view processed differently.
            - `Vertical lines` picks out upright shapes such as the landmarks. `Horizontal lines` picks out the
              long horizontal edges of the walls.

        ## Activity 2: View one pipeline
        1. In `Pipeline view`, choose another pipeline from the dropdown on the toolbar.
            - The window shows that pipeline's output. The couplings do not change, so the arrays keep showing all
              four.
        2. Choose `Unfiltered` to see the image before any pipeline runs.

        ## Activity 3: Edit a pipeline
        1. Choose `Vertical lines`, press `Edit pipeline`, and double-click the Gabor filter.
        2. Change `Orientation (degrees)` to 45 and press OK.
            - The `Vertical lines` array now responds to diagonals.
        3. Try other settings, such as the edge detection `Method`, or the `Threshold` value.

        ## Explore further
        - Press `Add pipeline` to make your own, then couple it to a new neuron array with the coupling manager.
        """.trimIndent()
    )
}

private const val SIZE = 40
private const val EDGES = "Edges"
private const val VERTICAL = "Vertical lines"
private const val HORIZONTAL = "Horizontal lines"
private const val THRESHOLD = "Threshold"

private fun gabor(orientation: Double) = GaborFilter().apply {
    orientationDegrees = orientation
    frequency = 0.15
    sigmaX = 3.0
    sigmaY = 3.0
    kernelSize = 11
}
