/**
 * Connecting what is selected in a network panel, as the 2 and 3 keys and the Connect menu do: what it creates, and
 * that undo and redo leave the connections carrying signal.
 */
package org.simbrain.network.gui

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.core.GapJunction
import org.simbrain.network.core.Network
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.Synapse
import org.simbrain.network.core.SynapseGroup
import org.simbrain.network.core.WeightMatrix
import org.simbrain.network.updaterules.ContinuousSigmoidalRule
import org.simbrain.util.awaitUntil
import org.simbrain.util.onEdt
import org.simbrain.util.point
import java.awt.event.ActionEvent
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.KeyStroke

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

    private suspend fun Network.addCollection(size: Int): NeuronCollection {
        val collection = NeuronCollection(addNeurons(size))
        addNetworkModel(collection, usePlacementManager = false)
        return collection
    }

    /** Whether [action] is enabled, and its tooltip, once it has caught up with the selection. */
    private fun stateOf(action: Action): Pair<Boolean, String> =
        onEdt { action.isEnabled to action.getValue(Action.SHORT_DESCRIPTION) as String }

    @Test
    fun `a neuron group connects to a single neuron with a synapse from each of its neurons`() = runBlocking {
        val collection = network.addCollection(3)
        val (neuron) = network.addNeurons(1)
        selectSourceAndTarget(listOf(collection), listOf(neuron))

        assertTrue(stateOf(panel.networkActions.connectSelectedModels).first)
        assertFalse(stateOf(panel.networkActions.connectWithWeightMatrix).first)
        panel.connectSelectedModelsDefault()

        assertEquals(collection.neuronList.toSet(), neuron.fanIn.map { it.source }.toSet())
    }

    @Test
    fun `an array and a single neuron can't be connected and the action says what can be`() = runBlocking {
        val array = NeuronArray(3)
        network.addNetworkModel(array)
        val (neuron) = network.addNeurons(1)
        selectSourceAndTarget(listOf(array), listOf(neuron))

        val (enabled, tooltip) = stateOf(panel.networkActions.connectSelectedModels)
        assertFalse(enabled)
        assertTrue("(Disabled: select a source and a target that can be connected)" in tooltip, tooltip)
    }

    @Test
    fun `layers are connected once by a weight matrix, which undo and redo take away and bring back`() = runBlocking {
        val (source, target) = List(2) { NeuronArray(2) }
        network.addNetworkModels(source, target)
        selectSourceAndTarget(listOf(source), listOf(target))
        panel.connectSelectedModelsDefault()
        panel.connectSelectedModelsDefault()
        val matrix = network.getModels<WeightMatrix>().single()

        panel.undoManager.undo()
        assertTrue(source.outgoingConnectors.isEmpty() && target.incomingConnectors.isEmpty())
        panel.undoManager.redo()
        assertSame(matrix, source.outgoingConnectors.single())
        assertSame(matrix, target.incomingConnectors.single())

        selectSourceAndTarget(listOf(source), listOf(target))
        val (enabled, tooltip) = stateOf(panel.networkActions.connectWithWeightMatrix)
        assertFalse(enabled)
        assertTrue("already connected by a weight matrix" in tooltip, tooltip)
    }

    @Test
    fun `neuron groups are connected once by a synapse group, which undo and redo take away and bring back`() = runBlocking {
        val source = network.addCollection(2)
        val target = network.addCollection(3)
        selectSourceAndTarget(listOf(source), listOf(target))
        panel.connectSelectedModelsCustom()
        panel.connectSelectedModelsCustom()
        val group = network.getModels<SynapseGroup>().single()

        panel.undoManager.undo()
        assertTrue(network.getModels<SynapseGroup>().isEmpty())
        assertTrue(target.neuronList.all { it.fanIn.isEmpty() })
        panel.undoManager.redo()

        assertSame(group, network.getModels<SynapseGroup>().single())
        assertEquals(6, group.synapses.size)
        assertSame(group, source.outgoingSg.single())
        assertTrue(target.neuronList.all { it.fanIn.size == 2 })
    }

    @Test
    fun `connecting neurons with the strategy in the preferences can be undone`() = runBlocking {
        val sources = network.addNeurons(10)
        val targets = network.addNeurons(10)
        selectSourceAndTarget(sources, targets)
        panel.connectSelectedModelsCustom()
        assertTrue(network.getModels<Synapse>().isNotEmpty())

        panel.undoManager.undo()

        assertTrue(network.getModels<Synapse>().isEmpty())
        assertTrue(targets.all { it.fanIn.isEmpty() })
        assertEquals(20, network.getModels<Neuron>().size)
    }

    @Test
    fun `a gap junction needs two voltage neurons that have none between them`() = runBlocking {
        val (a, b) = network.addNeurons(2)
        val action = panel.networkActions.connectWithGapJunction
        selectOnly(listOf(a, b))
        assertTrue("membrane potential" in stateOf(action).second, stateOf(action).second)

        listOf(a, b).forEach { it.updateRule = ContinuousSigmoidalRule() }
        panel.selectionManager.clear()
        selectOnly(listOf(a, b))
        assertTrue(stateOf(action).first)

        network.addNetworkModel(GapJunction(b, a))
        panel.selectionManager.clear()
        selectOnly(listOf(a, b))
        assertFalse(stateOf(action).first)
        assertTrue("already connected by a gap junction" in stateOf(action).second, stateOf(action).second)
    }

    @Test
    fun `undoing a wand prune lets the synapse carry signal again`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val synapse = Synapse(source, target, 0.1)
        network.addNetworkModel(synapse)
        val prune = PruneWeightsAction(threshold = 0.5)
        prune.beginAction(panel)
        prune.apply(synapse, panel, mutableMapOf())
        prune.endAction(panel, emptyMap())
        assertNull(source.fanOut[target])

        panel.undoManager.undo()

        assertSame(synapse, source.fanOut[target])
        assertEquals(listOf(synapse), target.fanIn.toList())
    }

    @Test
    fun `a wand stroke over connected neurons does not record their synapse as its own`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val synapse = Synapse(source, target)
        network.addNetworkModel(synapse)
        selectSourceAndTarget(listOf(source), listOf(target))
        val connect = ConnectFromSourceAction()
        connect.beginAction(panel)
        connect.apply(target, panel, mutableMapOf())
        connect.endAction(panel, emptyMap())

        assertNull(panel.undoManager.undo())
        assertSame(synapse, source.fanOut[target])
    }

    @Test
    fun `connect actions follow connections made and removed while the selection stays as it is`() = runBlocking {
        val (source, target) = List(2) { NeuronArray(2) }
        network.addNetworkModels(source, target)
        selectSourceAndTarget(listOf(source), listOf(target))
        val actions = listOf(panel.networkActions.connectSelectedModels, panel.networkActions.connectWithWeightMatrix)
        assertTrue(actions.all { stateOf(it).first })

        panel.connectSelectedModelsDefault()
        awaitUntil { actions.none { stateOf(it).first } }

        panel.undoManager.undo()
        awaitUntil { actions.all { stateOf(it).first } }
    }

    @Test
    fun `undoing a wand prune leaves alone neurons that have been connected again since`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val pruned = Synapse(source, target, 0.1)
        network.addNetworkModel(pruned)
        val prune = PruneWeightsAction(threshold = 0.5)
        prune.beginAction(panel)
        prune.apply(pruned, panel, mutableMapOf())
        prune.endAction(panel, emptyMap())
        val newer = Synapse(source, target, 0.9)
        network.addNetworkModel(newer)

        panel.undoManager.undo()
        assertSame(newer, source.fanOut[target])
        assertEquals(listOf(newer), target.fanIn.toList())

        panel.undoManager.redo()
        assertSame(newer, source.fanOut[target])
        assertEquals(listOf(newer), network.getModels<Synapse>().toList())
    }

    @Test
    fun `the 2 key connects what is selected`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        selectSourceAndTarget(listOf(source), listOf(target))
        val bound = panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke("2"))

        onEdt { panel.actionMap.get(bound).actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "2")) }

        awaitUntil { source.fanOut[target] != null }
    }

    @Test
    fun `the gap junction action joins two selected voltage neurons, with undo and redo`() = runBlocking {
        val cells = network.addNeurons(3)
        cells.forEach { it.updateRule = ContinuousSigmoidalRule() }
        val (a, b, c) = cells
        network.addNetworkModel(GapJunction(a, b))
        selectOnly(listOf(b, c))
        val action = panel.networkActions.connectWithGapJunction
        assertTrue(stateOf(action).first, stateOf(action).second)

        onEdt { action.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "4")) }
        awaitUntil { network.getModels<GapJunction>().size == 2 }
        val junction = network.getModels<GapJunction>().single { it.connects(b, c) }
        assertTrue(junction in b.gapJunctions && junction in c.gapJunctions)
        awaitUntil { panel.modelNodeMap.peek(junction) != null }

        panel.undoManager.undo()
        assertTrue(junction !in b.gapJunctions && junction !in c.gapJunctions)
        panel.undoManager.redo()
        assertTrue(junction in b.gapJunctions && junction in c.gapJunctions)
        assertEquals(2, network.getModels<GapJunction>().size)
    }

    @Test
    fun `the gap junction action also joins a source neuron and a selected one`() = runBlocking {
        val cells = network.addNeurons(3)
        cells.forEach { it.updateRule = ContinuousSigmoidalRule() }
        val (a, b, c) = cells
        val action = panel.networkActions.connectWithGapJunction
        selectSourceAndTarget(listOf(a), listOf(b))
        assertTrue(stateOf(action).first, stateOf(action).second)

        onEdt { action.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "4")) }
        awaitUntil { a.gapJunctions.any { it.connects(a, b) } }

        selectSourceAndTarget(listOf(a), listOf(a))
        assertTrue("two different neurons" in stateOf(action).second, stateOf(action).second)
        selectSourceAndTarget(listOf(a, b), listOf(c))
        assertTrue("select two neurons, or a source neuron and one other" in stateOf(action).second, stateOf(action).second)
    }
}
