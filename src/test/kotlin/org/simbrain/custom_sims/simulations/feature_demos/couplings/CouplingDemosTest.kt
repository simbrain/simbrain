/** Checks that the coupling demos show what their activities promise. */
package org.simbrain.custom_sims.simulations.feature_demos.couplings

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.custom_sims.NewSimulation
import org.simbrain.custom_sims.SimulationScope
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Network
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.NeuronCollection
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.couplings.*
import org.simbrain.world.odorworld.OdorWorldComponent
import org.simbrain.world.odorworld.entities.EntityType
import kotlin.math.hypot

class CouplingDemosTest {

    private suspend fun open(sim: NewSimulation): Pair<Workspace, Network> {
        val scope = SimulationScope()
        sim.task.invoke(scope, null)
        val network = scope.workspace.componentList.filterIsInstance<NetworkComponent>().first().network
        return scope.workspace to network
    }

    private inline fun <reified T : CouplingOperation<*, *>> Workspace.targetOf(): Any =
        couplingManager.couplings.first { it.transforms.firstOrNull() is T }.consumer.baseObject

    private fun Network.neuron(label: String) = getModels<Neuron>().first { it.label == label }

    @Test
    fun `scalar transforms follow the input`() = runBlocking {
        val (workspace, network) = open(scalarTransforms)
        network.neuron("Input").activation = -0.4
        workspace.iterateSuspend(1)
        assertEquals(-0.8, (workspace.targetOf<ScaleOperation>() as Neuron).activation, 1e-9)
        assertEquals(0.1, (workspace.targetOf<OffsetOperation>() as Neuron).activation, 1e-9)
        assertEquals(0.0, (workspace.targetOf<CoerceInOperation>() as Neuron).activation, 1e-9)
    }

    @Test
    fun `scalar outputs are consistent with the input when the sim opens`() = runBlocking {
        val (workspace, _) = open(scalarTransforms)
        assertEquals(0.5, (workspace.targetOf<OffsetOperation>() as Neuron).activation, 1e-9)
    }

    @Test
    fun `filters hold their last value when they block`() = runBlocking {
        val (workspace, network) = open(scalarTransforms)
        val input = network.neuron("Input")
        val threshold = workspace.targetOf<ThresholdOperation>() as Neuron
        val deadband = workspace.targetOf<DeadbandOperation>() as Neuron
        input.activation = 0.8
        workspace.iterateSuspend(1)
        input.activation = 0.2
        workspace.iterateSuspend(1)
        assertEquals(0.8, threshold.activation, 1e-9)
        input.activation = 0.1
        workspace.iterateSuspend(1)
        assertEquals(0.2, deadband.activation, 1e-9)
    }

    @Test
    fun `on change shows a value only on the update it changes`() = runBlocking {
        val (workspace, network) = open(scalarTransforms)
        val input = network.neuron("Input")
        val pulse = workspace.targetOf<OnChangeOperation>() as Neuron
        input.activation = 0.3
        workspace.iterateSuspend(1)
        assertEquals(0.3, pulse.activation, 1e-9)
        workspace.iterateSuspend(1)
        assertEquals(0.0, pulse.activation, 1e-9)
    }

    @Test
    fun `array transforms summarize and reshape`() = runBlocking {
        val (workspace, network) = open(arrayTransforms)
        val pattern = doubleArrayOf(0.2, -0.5, 0.3, 0.1, 0.4)
        network.getModels<NeuronCollection>().first { it.label == "Input array" }.activationArray = pattern
        network.neuron("Input").activation = 0.7
        workspace.iterateSuspend(1)
        assertEquals(0.1, (workspace.targetOf<MeanOperation>() as Neuron).activation, 1e-9)
        assertEquals(0.5, (workspace.targetOf<SumOperation>() as Neuron).activation, 1e-9)
        assertEquals(0.4, (workspace.targetOf<MaxOperation>() as Neuron).activation, 1e-9)
        assertEquals(0.3, (workspace.targetOf<ElementOperation>() as Neuron).activation, 1e-9)
        assertArrayEquals(doubleArrayOf(0.4, -1.0, 0.6, 0.2, 0.8),
            (workspace.targetOf<NormalizeOperation>() as NeuronCollection).activationArray, 1e-9)
        val broadcast = workspace.couplingManager.couplings.first { it.transforms.any { t -> t is BroadcastOperation } }
        assertArrayEquals(DoubleArray(5) { 1.4 }, (broadcast.consumer.baseObject as NeuronCollection).activationArray, 1e-9)
    }

    @Test
    fun `stimulus raises the plotted mean potential`() = runBlocking {
        suspend fun meanPotential(stimulus: Double): Double {
            val (workspace, network) = open(populationPlot)
            network.neuron("Stimulus").activation = stimulus
            val population = network.getModels<NeuronArray>().first()
            workspace.iterateSuspend(200)
            var total = 0.0
            repeat(100) {
                workspace.iterateSuspend(1)
                total += population.activationArray.average()
            }
            return total / 100
        }
        assertTrue(meanPotential(10.0) > meanPotential(0.0) + 2.0)
    }

    @Test
    fun `pursuer ends closer to the cheese than avoider`() = runBlocking {
        suspend fun finalDistance(wiring: Wiring): Double {
            val scope = SimulationScope()
            coupledVehicle.task.invoke(scope, null)
            val world = scope.workspace.componentList.filterIsInstance<OdorWorldComponent>().first().world
            val mouse = world.entityList.first { it.entityType == EntityType.Mouse }
            val cheese = world.entityList.first { it.entityType == EntityType.Swiss }
            scope.workspace.couplingManager.wire(mouse, wiring, 10.0)
            scope.workspace.iterateSuspend(400)
            return hypot(mouse.x - cheese.x, mouse.y - cheese.y)
        }
        assertTrue(finalDistance(Wiring.PURSUER) < finalDistance(Wiring.AVOIDER))
    }

    @Test
    fun `pursuer reaches the cheese at the default gain but not at gain 2`() = runBlocking {
        suspend fun reaches(gain: Double): Boolean {
            val scope = SimulationScope()
            coupledVehicle.task.invoke(scope, null)
            val world = scope.workspace.componentList.filterIsInstance<OdorWorldComponent>().first().world
            val mouse = world.entityList.first { it.entityType == EntityType.Mouse }
            val cheese = world.entityList.first { it.entityType == EntityType.Swiss }
            scope.workspace.couplingManager.wire(mouse, Wiring.PURSUER, gain)
            repeat(400) {
                scope.workspace.iterateSuspend(1)
                if (hypot(mouse.x - cheese.x, mouse.y - cheese.y) < 40) return true
            }
            return false
        }
        assertTrue(reaches(10.0))
        assertFalse(reaches(2.0))
    }
}
