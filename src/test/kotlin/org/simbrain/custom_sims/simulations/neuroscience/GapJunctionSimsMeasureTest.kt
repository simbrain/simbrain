/**
 * Temporary: measures the numbers the gap junction simulations' sidebars promise, using the real classes.
 */
package org.simbrain.custom_sims.simulations.neuroscience

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.custom_sims.SimulationScope
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.GapJunction
import org.simbrain.network.core.Network
import kotlin.math.hypot

class GapJunctionSimsMeasureTest {

    private suspend fun Network.settle(steps: Int = 1500) = repeat(steps) { updateSuspend() }

    @Test
    fun `basics sidebar numbers`() = runBlocking {
        val scope = SimulationScope()
        gapJunctionBasics.task.invoke(scope, null)
        val network = (scope.workspace.componentList.first { it is NetworkComponent } as NetworkComponent).network
        fun n(label: String) = network.freeNeurons.first { it.label == label }
        val (a, b) = listOf("A", "B").map(::n)
        val chain = (1..6).map { n("$it") }
        val junctions = network.getModels<GapJunction>()

        a.bias = 1.0
        network.settle()
        println("A=1 g=1: A=%.3f B=%.3f".format(a.membranePotential(), b.membranePotential()))
        assertEquals(0.667, a.membranePotential(), 0.01)
        assertEquals(0.333, b.membranePotential(), 0.01)

        a.bias = 0.0; b.bias = 1.0
        network.settle()
        println("B=1 g=1: A=%.3f B=%.3f".format(a.membranePotential(), b.membranePotential()))
        assertEquals(0.333, a.membranePotential(), 0.01)

        b.bias = 0.0; a.bias = 1.0
        junctions.forEach { it.conductance = 5.0 }
        network.settle()
        println("left=1 g=5: A=%.3f B=%.3f".format(a.membranePotential(), b.membranePotential()))
        junctions.forEach { it.conductance = 0.0 }
        network.settle()
        println("left=1 g=0: A=%.3f B=%.3f".format(a.membranePotential(), b.membranePotential()))

        chain.first().bias = 1.0
        for (g in listOf(1.0, 5.0)) {
            junctions.forEach { it.conductance = g }
            network.settle(3000)
            println("chain g=$g: " + chain.joinToString { "%.2f".format(it.membranePotential()) })
        }
    }

    @Test
    fun `sheet challenge numbers`() = runBlocking {
        val scope = SimulationScope()
        coupledSheet.task.invoke(scope, null)
        val network = (scope.workspace.componentList.first { it is NetworkComponent } as NetworkComponent).network
        setBlindSpot(network, true)
        assertTrue(hasBlindSpot(network))
        val target = coupledSheetTarget(network)
        val lights = network.freeNeurons.filter { it.clamped }
        assertEquals(13 * 13 - 9, lights.size)
        val junctions = network.getModels<GapJunction>()
        val cx = target.location.x - (12 * 36 + 150)
        val cy = target.location.y

        suspend fun measure(g: Double, lit: (Double) -> Boolean): Pair<Double, Int> {
            junctions.forEach { it.conductance = g }
            lights.forEach {
                val on = lit(hypot(it.location.x - cx, it.location.y - cy) / 36)
                it.activation = if (on) 1.0 else 0.0
            }
            network.freeNeurons.filter { !it.clamped }.forEach { it.clear() }
            network.settle(2500)
            return target.membranePotential() to lights.count { it.activation > 0.5 }
        }
        for (g in listOf(1.0, 2.0, 3.0, 5.0)) println("all lit g=$g: ${measure(g) { true }}")
        for (g in listOf(1.0, 3.0, 5.0)) println("ring g=$g: ${measure(g) { it < 2.9 }}")
        val disk = measure(5.0) { it <= 5.0 + 1e-6 }
        println("disk r5 g=5: $disk")
        assertTrue(disk.first >= 0.5)
        assertTrue(measure(3.0) { true }.first >= 0.5)
        assertTrue(measure(1.0) { true }.first < 0.5)

        setBlindSpot(network, false)
        assertEquals(13 * 13, network.freeNeurons.count { it.clamped })
        assertEquals(13 * 13, network.freeSynapses.size)
    }
}
