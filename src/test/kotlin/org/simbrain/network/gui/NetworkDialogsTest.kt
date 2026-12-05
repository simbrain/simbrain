package org.simbrain.network.gui

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.*
import org.simbrain.network.gui.dialogs.SynapseAdjustmentPanel
import org.simbrain.util.point

class NetworkDialogsTest {

    /** Add what [template] makes from [source], as the context menu of the source's node does. */
    private suspend fun <S : NetworkModel> NetworkPanel.addFrom(
        source: S,
        template: AttachedModelTemplate<S>
    ): List<NetworkModel> = addWithUndo(template.create(source), "Add from ${source.id}")

    @Test
    fun testUndoRedoFunctionality() = runBlocking {
        // Create a network, network component, and network panel
        val network = Network()
        val networkComponent = NetworkComponent("Test", network)
        val networkPanel = NetworkPanel(networkComponent)

        // Add some actions to the undo stack
        val neuron1 = Neuron()
        val neuron2 = Neuron()

        // Add first neuron with an undoable action
        network.addNetworkModelAsync(neuron1)
        networkPanel.undoManager.addUndoableAction(
            description = "Add neuron 1",
            undo = { neuron1.delete() },
            redo = { network.addNetworkModel(neuron1, usePlacementManager = false, useAutoAssignedId = false) }
        )

        // Add second neuron with an undoable action
        network.addNetworkModelAsync(neuron2)
        networkPanel.undoManager.addUndoableAction(
            description = "Add neuron 2",
            undo = { neuron2.delete() },
            redo = { network.addNetworkModel(neuron2, usePlacementManager = false, useAutoAssignedId = false) }
        )

        // Verify that there are 2 actions in the undo stack
        assertEquals(2, networkPanel.undoManager.undoStack.size, "There should be 2 actions in the undo stack")
        assertEquals(0, networkPanel.undoManager.redoStack.size, "The redo stack should be empty")

        // Verify the descriptions of the actions in the undo stack
        assertEquals("Add neuron 2", networkPanel.undoManager.undoStack.peek().description, "The top action in the undo stack should be 'Add neuron 2'")
        assertEquals("Add neuron 1", networkPanel.undoManager.undoStack[0].description, "The bottom action in the undo stack should be 'Add neuron 1'")

        // Perform an undo operation to move an item from the undo stack to the redo stack
        networkPanel.undoManager.undo()

        // Verify that one action was moved from the undo stack to the redo stack
        assertEquals(1, networkPanel.undoManager.undoStack.size, "There should be 1 action in the undo stack after undo")
        assertEquals(1, networkPanel.undoManager.redoStack.size, "There should be 1 action in the redo stack after undo")

        // Verify the descriptions of the actions in the stacks
        assertEquals("Add neuron 1", networkPanel.undoManager.undoStack.peek().description, "The action in the undo stack should be 'Add neuron 1'")
        assertEquals("Add neuron 2", networkPanel.undoManager.redoStack.peek().description, "The action in the redo stack should be 'Add neuron 2'")

        // Verify that the neuron was actually removed from the network
        assertEquals(1, network.flatNeuronList.size, "There should be 1 neuron in the network after undo")
        assertFalse(network.flatNeuronList.contains(neuron2), "Neuron 2 should not be in the network after undo")

        // Perform another undo operation
        networkPanel.undoManager.undo()

        // Verify that another action was moved from the undo stack to the redo stack
        assertEquals(0, networkPanel.undoManager.undoStack.size, "The undo stack should be empty after two undos")
        assertEquals(2, networkPanel.undoManager.redoStack.size, "There should be 2 actions in the redo stack after two undos")

        // Verify that the neuron was actually removed from the network
        assertEquals(0, network.flatNeuronList.size, "There should be no neurons in the network after two undos")

        // Perform a redo operation
        networkPanel.undoManager.redo()

        // Verify that an action was moved from the redo stack to the undo stack
        assertEquals(1, networkPanel.undoManager.undoStack.size, "There should be 1 action in the undo stack after redo")
        assertEquals(1, networkPanel.undoManager.redoStack.size, "There should be 1 action in the redo stack after redo")

        // Verify that the neuron was actually added back to the network
        assertEquals(1, network.flatNeuronList.size, "There should be 1 neuron in the network after redo")
        assertTrue(network.flatNeuronList.contains(neuron1), "Neuron 1 should be in the network after redo")

        // Perform another redo operation
        networkPanel.undoManager.redo()

        // Verify that another action was moved from the redo stack to the undo stack
        assertEquals(2, networkPanel.undoManager.undoStack.size, "There should be 2 actions in the undo stack after two redos")
        assertEquals(0, networkPanel.undoManager.redoStack.size, "The redo stack should be empty after two redos")

        // Verify that the neuron was actually added back to the network
        assertEquals(2, network.flatNeuronList.size, "There should be 2 neurons in the network after two redos")
        assertTrue(network.flatNeuronList.contains(neuron2), "Neuron 2 should be in the network after two redos")

        // This test verifies that the UndoManager correctly maintains the undo and redo stacks
        // and that the undo and redo operations work as expected, which is what the
        // showUndoHistoryDialog's "Go To Selected Point" button would use
    }

    @Test
    fun `cnn layer creation actions are undoable and redoable`() = runBlocking {
        val network = Network()
        val networkComponent = NetworkComponent("Test", network)
        val networkPanel = NetworkPanel(networkComponent)

        val sourceTensorLayer = TensorLayer(TensorShape(8, 8, 1)).apply {
            setLocation(100.0, 100.0)
        }
        network.addNetworkModel(sourceTensorLayer, usePlacementManager = false)

        val convTarget = networkPanel.addFrom(
            sourceTensorLayer,
            ConvLayerTemplate().apply {
                kernelSize = 3
                stride = 1
                numFilters = 2
            }
        ).first() as TensorLayer
        val poolTarget = networkPanel.addFrom(
            convTarget,
            PoolLayerTemplate().apply {
                poolSize = 2
                stride = 2
            }
        ).first() as TensorLayer
        networkPanel.addFrom(poolTarget, FlattenLayerTemplate())

        assertEquals(3, networkPanel.undoManager.undoStack.size)
        assertEquals(0, networkPanel.undoManager.redoStack.size)
        assertEquals(3, network.getModels<TensorLayer>().size)
        assertEquals(1, network.getModels<ConvolutionConnector>().size)
        assertEquals(1, network.getModels<PoolingConnector>().size)
        assertEquals(1, network.getModels<FlattenConnector>().size)
        assertEquals(1, network.getModels<NeuronArray>().size)

        networkPanel.undoManager.undo() // flatten
        assertEquals(2, networkPanel.undoManager.undoStack.size)
        assertEquals(1, networkPanel.undoManager.redoStack.size)
        assertEquals(0, network.getModels<FlattenConnector>().size)
        assertEquals(0, network.getModels<NeuronArray>().size)

        networkPanel.undoManager.undo() // pool
        assertEquals(1, networkPanel.undoManager.undoStack.size)
        assertEquals(2, networkPanel.undoManager.redoStack.size)
        assertEquals(2, network.getModels<TensorLayer>().size)
        assertEquals(1, network.getModels<ConvolutionConnector>().size)
        assertEquals(0, network.getModels<PoolingConnector>().size)

        networkPanel.undoManager.undo() // conv
        assertEquals(0, networkPanel.undoManager.undoStack.size)
        assertEquals(3, networkPanel.undoManager.redoStack.size)
        assertEquals(1, network.getModels<TensorLayer>().size)
        assertEquals(0, network.getModels<ConvolutionConnector>().size)

        networkPanel.undoManager.redo() // conv
        networkPanel.undoManager.redo() // pool
        networkPanel.undoManager.redo() // flatten

        assertEquals(3, networkPanel.undoManager.undoStack.size)
        assertEquals(0, networkPanel.undoManager.redoStack.size)
        assertEquals(3, network.getModels<TensorLayer>().size)
        assertEquals(1, network.getModels<ConvolutionConnector>().size)
        assertEquals(1, network.getModels<PoolingConnector>().size)
        assertEquals(1, network.getModels<FlattenConnector>().size)
        assertEquals(1, network.getModels<NeuronArray>().size)
    }

    @Test
    fun `add neuron array action undo redo restores connector endpoints`() = runBlocking {
        val network = Network()
        val networkComponent = NetworkComponent("Test", network)
        val networkPanel = NetworkPanel(networkComponent)

        val sourceArray = NeuronArray(3).apply {
            label = "Source"
            location = point(100.0, 100.0)
            isClamped = true
        }
        network.addNetworkModel(sourceArray, usePlacementManager = false)

        val added = networkPanel.addFrom(sourceArray, NeuronArray.CreationTemplate().apply { numNodes = 2 })
        val targetArray = added[0] as NeuronArray
        val connector = added[1] as WeightMatrix
        connector.setWeights(doubleArrayOf(1.0, 0.5, 0.0, 0.0, 0.0, 1.0))

        val targetId = targetArray.id
        val connectorId = connector.id
        assertEquals(2, network.getModels<NeuronArray>().size)
        assertEquals(1, network.getModels<WeightMatrix>().size)

        networkPanel.undoManager.undo()
        assertEquals(1, network.getModels<NeuronArray>().size)
        assertEquals(0, network.getModels<WeightMatrix>().size)

        networkPanel.undoManager.redo()
        val restoredTarget = network.getModels<NeuronArray>().first { it.id == targetId }
        val restoredConnector = network.getModels<WeightMatrix>().first { it.id == connectorId }

        assertEquals(sourceArray, restoredConnector.source)
        assertEquals(restoredTarget, restoredConnector.target)
        assertTrue(sourceArray.outgoingConnectors.contains(restoredConnector))
        assertTrue(restoredTarget.incomingConnectors.contains(restoredConnector))

        sourceArray.setActivations(doubleArrayOf(1.0, 0.5, 0.2))
        network.update()
        assertArrayEquals(doubleArrayOf(1.25, 0.2), restoredTarget.activationArray, 0.001)
    }

    @Test
    fun `flatten layer undo redo restores incoming connector registration`() = runBlocking {
        val network = Network()
        val networkComponent = NetworkComponent("Test", network)
        val networkPanel = NetworkPanel(networkComponent)

        val sourceTensor = TensorLayer(TensorShape(2, 2, 1)).apply {
            isClamped = true
            activations = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
        }
        network.addNetworkModel(sourceTensor, usePlacementManager = false)

        networkPanel.addFrom(sourceTensor, FlattenLayerTemplate())
        val targetArray = network.getModels<NeuronArray>().single()
        val connector = network.getModels<FlattenConnector>().single()
        val targetId = targetArray.id
        val connectorId = connector.id

        assertTrue(targetArray.incomingFlattenConnectors.contains(connector))

        networkPanel.undoManager.undo()
        assertEquals(0, network.getModels<NeuronArray>().size)
        assertEquals(0, network.getModels<FlattenConnector>().size)

        networkPanel.undoManager.redo()
        val restoredTarget = network.getModels<NeuronArray>().single { it.id == targetId }
        val restoredConnector = network.getModels<FlattenConnector>().single { it.id == connectorId }

        assertEquals(sourceTensor, restoredConnector.source)
        assertEquals(restoredTarget, restoredConnector.target)
        assertTrue(restoredTarget.incomingFlattenConnectors.contains(restoredConnector))

        network.update()
        assertArrayEquals(sourceTensor.activations, restoredTarget.activationArray, 0.001)
    }

    @Test
    fun `synapse adjustment panel builds for a set of synapses`() {
        val source = Neuron()
        val target = Neuron()
        val panel = SynapseAdjustmentPanel(listOf(Synapse(source, target, 0.5), Synapse(target, source, -0.5)))
        assertTrue(panel.componentCount > 0)
    }
}
