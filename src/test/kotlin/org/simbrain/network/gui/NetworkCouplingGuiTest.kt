/**
 * Couplings in a network panel: making them from the selection, their nodes, their edit dialog, and what undo, redo
 * and paste do with them.
 */
package org.simbrain.network.gui

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.core.Network
import org.simbrain.network.core.NetworkCoupling
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.Synapse
import org.simbrain.network.core.SynapseGroup
import org.simbrain.network.gui.dialogs.NetworkCouplingDialog
import org.simbrain.network.gui.nodes.NetworkCouplingNode
import org.simbrain.util.awaitUntil
import org.simbrain.util.onEdt
import org.simbrain.util.point
import org.simbrain.workspace.couplings.AttributeLookup
import java.awt.event.ActionEvent
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.KeyStroke

class NetworkCouplingGuiTest : NetworkPanelDeleteUndoTestBase() {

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

    private fun stateOf(action: Action): Pair<Boolean, String> =
        onEdt { action.isEnabled to action.getValue(Action.SHORT_DESCRIPTION) as String }

    private fun couplings() = network.getModels<NetworkCoupling>().toList()

    private fun nodeOf(coupling: NetworkCoupling): NetworkCouplingNode {
        awaitUntil { panel.modelNodeMap.peek(coupling) != null }
        return panel.modelNodeMap.peek(coupling) as NetworkCouplingNode
    }

    private suspend fun addCoupling(source: NetworkModel, target: NetworkModel): NetworkCoupling {
        val coupling = NetworkCoupling(source, target)
        network.addNetworkModel(coupling)
        nodeOf(coupling)
        return coupling
    }

    @Test
    fun `the coupling action joins the source to the selected neuron once and undo and redo follow`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        source.clamped = true
        source.activation = 0.5
        selectSourceAndTarget(listOf(source), listOf(target))
        val action = panel.networkActions.connectWithCoupling
        awaitUntil { stateOf(action).first }

        panel.connectWithCouplings()
        val coupling = couplings().single()
        assertSame(source, coupling.source)
        assertSame(target, coupling.target)
        nodeOf(coupling)
        awaitUntil { !stateOf(action).first }
        assertTrue("(Disabled: already connected by a coupling)" in stateOf(action).second, stateOf(action).second)
        panel.connectWithCouplings()
        assertEquals(1, couplings().size)

        panel.undoManager.undo()
        assertTrue(couplings().isEmpty())
        awaitUntil { panel.modelNodeMap.peek(coupling) == null }
        awaitUntil { stateOf(action).first }

        panel.undoManager.redo()
        assertEquals(listOf(coupling), couplings())
        nodeOf(coupling)
        network.update()
        assertEquals(0.5, target.activation, 1e-12)
    }

    @Test
    fun `the 5 key still toggles weight visibility`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        selectSourceAndTarget(listOf(source), listOf(target))
        awaitUntil { stateOf(panel.networkActions.connectWithCoupling).first }
        val bound = panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke("5"))
        val visible = onEdt { panel.freeWeightsVisible }

        onEdt { panel.actionMap.get(bound).actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "5")) }

        awaitUntil { panel.freeWeightsVisible != visible }
        assertTrue(couplings().isEmpty())
    }

    @Test
    fun `a coupling to a synapse inside a synapse group is added without a node and without stalling`() = runBlocking {
        val left = NeuronCollection(network.addNeurons(2))
        val right = NeuronCollection(network.addNeurons(2))
        network.addNetworkModels(left, right)
        val group = SynapseGroup(left, right)
        network.addNetworkModel(group)
        val (neuron) = network.addNeurons(1)
        awaitUntil { panel.modelNodeMap.peek(neuron) != null && panel.modelNodeMap.peek(group) != null }
        val coupling = NetworkCoupling(neuron, group.synapses.first())

        withTimeout(5000) { network.addNetworkModel(coupling) }

        assertEquals(listOf(coupling), couplings())
        assertNull(panel.modelNodeMap.peek(coupling))
    }

    @Test
    fun `synapses selected along with neurons are not coupled to`() = runBlocking {
        val (source, first, second) = network.addNeurons(3)
        val synapse = Synapse(first, second)
        network.addNetworkModel(synapse)
        selectSourceAndTarget(listOf(source), listOf(first, second, synapse))

        panel.connectWithCouplings()

        assertEquals(setOf(first, second), couplings().map { it.target }.toSet())
    }

    @Test
    fun `a synapse selected by itself is coupled to`() = runBlocking {
        val (source, first, second) = network.addNeurons(3)
        val synapse = Synapse(first, second)
        network.addNetworkModel(synapse)
        selectSourceAndTarget(listOf(source), listOf(synapse))

        panel.connectWithCouplings()

        assertSame(synapse, couplings().single().target)
        nodeOf(couplings().single())
        Unit
    }

    @Test
    fun `a group is coupled to a single neuron through its mean`() = runBlocking {
        val collection = NeuronCollection(network.addNeurons(3))
        network.addNetworkModel(collection, usePlacementManager = false)
        val neuron = Neuron().apply { location = point(100, 200) }
        network.addNetworkModel(neuron, usePlacementManager = false)
        selectSourceAndTarget(listOf(collection), listOf(neuron))

        panel.connectWithCouplings()

        assertEquals(listOf("Mean"), couplings().single().transforms.map { it.displayLabel })
    }

    @Test
    fun `nothing that can be coupled leaves the action off and says why`() = runBlocking {
        val (neuron) = network.addNeurons(1)
        selectSourceAndTarget(listOf(neuron), listOf(neuron))

        val action = panel.networkActions.connectWithCoupling
        awaitUntil { "a coupling joins two different objects" in stateOf(action).second }
        assertFalse(stateOf(action).first)
    }

    @Test
    fun `deleting an end takes the coupling and its node away and undo brings both back`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val coupling = addCoupling(source, target)

        selectOnly(target)
        panel.deleteSelectedObjects()
        assertTrue(couplings().isEmpty())
        awaitUntil { panel.modelNodeMap.peek(coupling) == null }

        panel.undoManager.undo()
        assertEquals(listOf(coupling), couplings())
        nodeOf(coupling)
        source.clamped = true
        source.activation = 0.25
        network.update()
        assertEquals(0.25, target.activation, 1e-12)
    }

    @Test
    fun `pasting two neurons with a coupling copies it onto the pasted neurons`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val coupling = addCoupling(source, target)
        coupling.label = "Drive"

        Clipboard.add(listOf(source, target, coupling))
        Clipboard.paste(panel)

        val pasted = couplings().single { it !== coupling }
        assertEquals("Drive", pasted.label)
        assertTrue(pasted.source !== source && pasted.target !== target)
        assertEquals(setOf(pasted.source, pasted.target), network.getModels<Neuron>().toSet() - setOf(source, target))
    }

    @Test
    fun `pasting a coupling without both of its ends drops it`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val coupling = addCoupling(source, target)

        Clipboard.add(listOf(source, coupling))
        Clipboard.paste(panel)

        assertEquals(3, network.getModels<Neuron>().size)
        assertEquals(listOf(coupling), couplings())
    }

    @Test
    fun `the dialog fits the transforms to what is chosen and OK applies the route undoably`() = runBlocking {
        val (source, target) = List(2) { NeuronArray(3) }
        network.addNetworkModels(source, target)
        val coupling = addCoupling(source, target)
        val direct = coupling.consumer
        val matrix = AttributeLookup.consumers(target).first { it.method.name == "addInputs" && it != direct }

        val dialog = onEdt { NetworkCouplingDialog(panel, coupling) }
        onEdt { dialog.choose(consumer = matrix) }
        assertEquals(listOf("To matrix"), onEdt { dialog.chain.map { it.name } })
        assertTrue(onEdt { dialog.okButton.isEnabled })
        onEdt { dialog.okButton.doClick() }

        assertEquals(matrix, coupling.consumer)
        assertEquals(1, coupling.transforms.size)
        panel.undoManager.undo()
        assertEquals(direct, coupling.consumer)
        assertTrue(coupling.transforms.isEmpty())
        panel.undoManager.redo()
        assertEquals(matrix, coupling.consumer)
    }

    @Test
    fun `the dialog leaves the route and the undo history alone when only the label changes`() = runBlocking {
        val (source, target) = network.addNeurons(2)
        val coupling = addCoupling(source, target)

        val dialog = onEdt { NetworkCouplingDialog(panel, coupling) }
        onEdt { dialog.okButton.doClick() }

        assertNull(panel.undoManager.undo())
    }

    @Test
    fun `the dialog warns when the target would get the wrong number of values`() = runBlocking {
        val source = NeuronArray(8)
        val target = NeuronArray(5)
        network.addNetworkModels(source, target)
        val coupling = addCoupling(source, target)

        val dialog = onEdt { NetworkCouplingDialog(panel, coupling) }

        assertEquals("Sends 8 values, but ${target.id} takes 5", onEdt { dialog.statusLabel.text })
        assertTrue(onEdt { dialog.okButton.isEnabled })
    }

    @Test
    fun `a coupling that can't carry its value says so in its tooltip`() = runBlocking {
        val source = NeuronArray(8)
        val target = NeuronArray(5)
        network.addNetworkModels(source, target)
        val coupling = addCoupling(source, target)
        val node = nodeOf(coupling)
        assertTrue("Sends 8 values" in onEdt { node.toolTipText }, onEdt { node.toolTipText })

        network.update()

        assertNotNull(coupling.failure)
        assertTrue("Not carried: " in onEdt { node.toolTipText }, onEdt { node.toolTipText })
    }
}
