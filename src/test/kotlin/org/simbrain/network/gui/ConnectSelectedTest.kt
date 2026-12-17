/**
 * Connecting what is selected in a network panel, as the 2 and 3 keys and the Connect menu do: what it creates, and
 * that undo and redo leave the connections carrying signal.
 */
package org.simbrain.network.gui

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.core.Network
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.Synapse
import org.simbrain.util.point

class ConnectSelectedTest : NetworkPanelDeleteUndoTestBase() {

    private suspend fun Network.addNeurons(count: Int): List<Neuron> {
        val neurons = List(count) { i -> Neuron().apply { location = point(i * 100, 0) } }
        addNetworkModels(neurons, usePlacementManager = false)
        return neurons
    }

    private suspend fun selectSourceAndTarget(sources: List<NetworkModel>, targets: List<NetworkModel>) {
        selectOnly(sources)
        panel.selectionManager.convertSelectedNodesToSourceNodes()
        selectOnly(targets)
    }

    @Test
    fun `redoing a connection between neurons lets it carry signal again`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        selectSourceAndTarget(listOf(source), listOf(target))
        panel.connectSelectedModelsDefault()

        panel.undoManager.undo()
        assertNull(source.fanOut[target])
        panel.undoManager.redo()

        val synapse = network.getModels<Synapse>().single()
        assertSame(synapse, source.fanOut[target])
        assertEquals(listOf(synapse), target.fanIn.toList())
        source.activation = 1.0
        network.update()
        assertEquals(1.0, target.activation, 1e-9)
    }

    @Test
    fun `connecting neurons that are already connected leaves their synapse alone`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val synapse = Synapse(source, target, 0.5)
        network.addNetworkModel(synapse)
        selectSourceAndTarget(listOf(source), listOf(target))
        panel.connectSelectedModelsDefault()

        assertNull(panel.undoManager.undo(), "nothing was connected, so there is nothing to undo")
        assertSame(synapse, source.fanOut[target])
        assertEquals(listOf(synapse), network.getModels<Synapse>().toList())
    }

    @Test
    fun `connecting with nothing to connect leaves the undo history alone`() = runBlocking {
        val array = NeuronArray(3)
        network.addNetworkModel(array)
        val (neuron) = network.addNeurons(1)
        selectSourceAndTarget(listOf(array), listOf(neuron))
        panel.connectSelectedModelsDefault()

        assertTrue(network.getModels<Synapse>().isEmpty())
        assertNull(panel.undoManager.undo())
    }
}
