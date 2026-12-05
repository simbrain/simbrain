/**
 * The Image World feature demos build and deliver what their sidebars describe.
 */
package org.simbrain.custom_sims.simulations.feature_demos.imageworld

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.custom_sims.NewSimulation
import org.simbrain.custom_sims.SimulationScope
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.NeuronArray
import org.simbrain.workspace.Workspace
import org.simbrain.world.imageworld.ImageWorldComponent

class ImageWorldDemosTest {

    private suspend fun open(sim: NewSimulation): Workspace {
        val scope = SimulationScope()
        sim.task.invoke(scope, null)
        return scope.workspace
    }

    @Test
    fun `each pipeline fills its own neuron array`() {
        val workspace = runBlocking { open(imagePipelines).also { it.iterateSuspend(3) } }
        val arrays = workspace.componentList.filterIsInstance<NetworkComponent>().first()
            .network.getModels<NeuronArray>()
        assertEquals(4, arrays.size)
        arrays.forEach { array ->
            val values = array.activationArray
            assertTrue(values.maxOrNull()!! - values.minOrNull()!! > 0.1) {
                "${array.label} shows no image: ${values.minOrNull()}..${values.maxOrNull()}"
            }
        }
    }

    @Test
    fun `choosing a pipeline changes the image the world shows`() {
        val workspace = runBlocking { open(imagePipelines).also { it.iterateSuspend(3) } }
        val world = workspace.componentList.filterIsInstance<ImageWorldComponent>().first().world
        val shown = listOf("Edges", "Threshold").map { name ->
            runBlocking { world.setCurrentPipeline(name) }
            world.currentBufferedImage.getRGB(0, 0, world.currentBufferedImage.width, world.currentBufferedImage.height, null, 0, world.currentBufferedImage.width)
        }
        assertFalse(shown[0].contentEquals(shown[1]))
    }

    @Test
    fun `only the demo's pipelines are listed`() {
        val workspace = runBlocking { open(imagePipelines) }
        val world = workspace.componentList.filterIsInstance<ImageWorldComponent>().first().world
        assertEquals(
            listOf("Unfiltered", "Edges", "Vertical lines", "Horizontal lines", "Threshold"),
            world.imagePipelineCollection.pipelines.map { it.name }
        )
    }

    @Test
    fun `the arrays are laid out in a square`() {
        val workspace = runBlocking { open(imagePipelines) }
        val arrays = workspace.componentList.filterIsInstance<NetworkComponent>().first().network.getModels<NeuronArray>()
        assertEquals(2, arrays.map { it.location.x }.distinct().size)
        assertEquals(2, arrays.map { it.location.y }.distinct().size)
    }

    @Test
    fun `the output image is the negative of the input drawing`() {
        val workspace = runBlocking { open(imagesInAndOut).also { it.iterateSuspend(2) } }
        val network = workspace.componentList.filterIsInstance<NetworkComponent>().first().network
        val input = network.getModels<NeuronArray>().first { it.label == "Input" }
        val worlds = workspace.componentList.filterIsInstance<ImageWorldComponent>()
        val output = worlds.first { it.name == "Output image" }.world.imagePipelineCollection.pipelines
            .first { it.name == "Unfiltered" }.brightness
        val expected = input.activationArray.map { 1.0 - it }.toDoubleArray()
        assertTrue(input.activationArray.count { it > 0.5 } > 10)
        assertArrayEquals(expected, output, 0.01)
    }
}
