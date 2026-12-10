/**
 * The Insert menu's entries for the kinds of model in [networkModelTypes], and the dialog that creates one.
 */
package org.simbrain.network.gui

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Network
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.NetworkModelTemplate
import org.simbrain.network.core.NetworkModelType
import org.simbrain.network.core.AttachedModelTemplate
import org.simbrain.network.core.AttachedModelType
import org.simbrain.network.core.ConvolutionConnector
import org.simbrain.network.core.FlattenConnector
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.TensorLayer
import org.simbrain.network.core.TensorShape
import org.simbrain.network.core.attachedModelTypes
import org.simbrain.network.core.connecting
import org.simbrain.network.core.networkModelTypes
import org.simbrain.network.core.sizedToFit
import org.simbrain.network.gui.dialogs.LayeredNetworkCreationPanel
import org.simbrain.network.subnetworks.BackpropNetwork
import org.simbrain.network.subnetworks.CnnPreset
import org.simbrain.network.subnetworks.ConvolutionalNeuralNetwork
import org.simbrain.network.subnetworks.FeedForward
import org.simbrain.network.subnetworks.LayerType
import org.simbrain.network.subnetworks.Subnetwork
import org.simbrain.network.updaterules.LinearRule
import org.simbrain.network.updaterules.SigmoidalRule
import org.simbrain.util.StandardDialog
import org.simbrain.util.awaitUntil
import java.awt.Component
import java.awt.Container
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.Action
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.SwingUtilities

class ModelCreationTest {

    private fun newPanel(): NetworkPanel {
        lateinit var panel: NetworkPanel
        SwingUtilities.invokeAndWait { panel = NetworkPanel(NetworkComponent("net1")) }
        return panel
    }

    private fun <T> onSwing(block: () -> T): T {
        var result: T? = null
        SwingUtilities.invokeAndWait { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun JMenu.itemNames() = menuComponents.filterIsInstance<JMenuItem>().map { it.text }

    @Test
    fun `the insert menu lists each kind of model that is not a subnetwork`() {
        val panel = newPanel()
        val names = onSwing { panel.insertMenu.itemNames() }
        val expected = listOf(
            "Add neuron collection...", "Add neuron array...", "Add tensor layer...", "Add classifier...", "Add activation sequence...",
            "Add language model...", "Add tiny language model..."
        )
        assertEquals(expected, names.filter { it in expected })
    }

    @Test
    fun `the insert menu's entries keep their shortcuts`() {
        val panel = newPanel()
        val shortcuts = panel.networkActions.addModelActions.associate {
            it.getValue(Action.NAME) to (it.getValue(Action.ACCELERATOR_KEY) as KeyStroke?)
        }
        fun shift(key: Int) = KeyStroke.getKeyStroke(key, InputEvent.SHIFT_DOWN_MASK)
        assertEquals(
            mapOf(
                "Add neuron collection..." to KeyStroke.getKeyStroke(KeyEvent.VK_G, 0),
                "Add neuron array..." to KeyStroke.getKeyStroke(KeyEvent.VK_Y, 0),
                "Add tensor layer..." to shift(KeyEvent.VK_T),
                "Add classifier..." to null,
                "Add activation sequence..." to null,
                "Add language model..." to shift(KeyEvent.VK_L),
                "Add tiny language model..." to shift(KeyEvent.VK_M)
            ),
            shortcuts
        )
    }

    @Test
    fun `the subnetwork menu lists the kinds from the list among those built by hand, in alphabetical order`() {
        val panel = newPanel()
        assertEquals(
            listOf(
                "Backprop network...", "BPTT (backprop through time)...", "Competitive network...",
                "Convolutional neural network...", "Feed forward network...", "Hopfield network...",
                "Restricted Boltzmann machine...", "SOM network...", "SRN (simple recurrent network)..."
            ),
            onSwing { panel.newNetworkMenu.itemNames() }
        )
    }

    @Test
    fun `accepting a creation dialog adds the model, and undo and redo take it out and put it back`() {
        // A language model asks for its weights
        for (type in networkModelTypes.filterNot { it.typeName == "languagemodel" }) {
            val panel = newPanel()
            val network = panel.network
            onSwing {
                val dialog: StandardDialog = panel.createModelCreationDialog(type)
                assertEquals("Create ${type.label}", dialog.title)
                dialog.okButton.doClick()
            }
            // A neuron collection brings its neurons with it
            val model: NetworkModel = network.allModels.single { it !is Neuron }
            assertEquals(type.newTemplate().create(network)::class, model::class, type.typeName)
            val parts = (model as? Subnetwork)?.modelList?.all?.mapNotNull { it.id }?.sorted()

            runBlocking {
                withTimeout(30_000) {
                    assertEquals("Add ${type.label}", panel.undoManager.undo()?.description)
                    assertTrue(network.allModels.isEmpty(), type.typeName)
                    panel.undoManager.redo()
                }
            }
            assertSame(model, network.allModels.single { it !is Neuron }, type.typeName)
            assertEquals(parts, (model as? Subnetwork)?.modelList?.all?.mapNotNull { it.id }?.sorted(), type.typeName)
        }
    }

    private fun Container.allDescendants(): List<Component> =
        components.flatMap { listOf(it) + ((it as? Container)?.allDescendants() ?: emptyList()) }

    private inline fun <reified T : Component> Container.descendants(): List<T> = allDescendants().filterIsInstance<T>()

    @Test
    fun `a layered network is made with the size and type chosen in each row of its dialog`() {
        val panel = newPanel()
        val type = networkModelTypes.first { it.typeName == "backprop" }
        onSwing {
            val dialog = panel.createModelCreationDialog(type)
            // Rows run from the output layer at the top to the input layer
            val (outputRow, hiddenRow, inputRow) = dialog.contentPane.descendants<LayeredNetworkCreationPanel.LayerCreationPanel>()
            outputRow.descendants<JTextField>().single().text = "2"
            outputRow.descendants<JComboBox<*>>().single().selectedItem = LayerType.LINEAR
            hiddenRow.descendants<JTextField>().single().text = "7"
            inputRow.descendants<JTextField>().single().text = "3"
            dialog.okButton.doClick()
        }
        val layers = (panel.network.allModels.single() as BackpropNetwork).layerList
        assertEquals(listOf(3, 7, 2), layers.map { it.size })
        assertEquals(listOf(LinearRule::class, SigmoidalRule::class, LinearRule::class), layers.map { it.updateRule::class })
    }

    @Test
    fun `a layered network dialog shows a row for each of the number of layers asked for`() {
        val panel = newPanel()
        val type = networkModelTypes.first { it.typeName == "feedforward" }
        onSwing {
            val dialog = panel.createModelCreationDialog(type)
            val editor = dialog.contentPane as LayeredNetworkCreationPanel
            // The first field holds the number of layers
            editor.descendants<JTextField>().first().text = "5"
            editor.descendants<JButton>().first { it.text == "Change" }.doClick()
            assertEquals(
                listOf("Output layer", "Hidden layer 3", "Hidden layer 2", "Hidden layer 1", "Input layer"),
                editor.descendants<LayeredNetworkCreationPanel.LayerCreationPanel>()
                    .map { row -> row.descendants<JLabel>().first().text }
            )
            dialog.okButton.doClick()
        }
        assertEquals(5, (panel.network.allModels.single() as FeedForward).layerList.size)
    }

    @Test
    fun `a layered network dialog with a row that is not a number of neurons says so and stays open`() {
        val panel = newPanel()
        val type = networkModelTypes.first { it.typeName == "feedforward" }
        val problems = mutableListOf<String>()
        var closed = false
        onSwing {
            val dialog = panel.createModelCreationDialog(type) { problems += it }
            dialog.addCloseTask { closed = true }
            dialog.contentPane.descendants<LayeredNetworkCreationPanel.LayerCreationPanel>().last()
                .descendants<JTextField>().single().text = "many"
            dialog.okButton.doClick()
        }
        assertEquals(listOf("Input layer needs a whole number of neurons, 1 or more."), problems)
        assertEquals(false, closed)
        assertTrue(panel.network.allModels.isEmpty())
    }

    @Test
    fun `choosing a preset in the convolutional network dialog replaces its layers`() {
        val panel = newPanel()
        val type = networkModelTypes.first { it.typeName == "cnn" }
        onSwing {
            val dialog = panel.createModelCreationDialog(type)
            dialog.contentPane.descendants<JComboBox<*>>().first().selectedItem = CnnPreset.LENET
            dialog.okButton.doClick()
        }
        val network = panel.network.allModels.single() as ConvolutionalNeuralNetwork
        assertEquals(listOf(400, 120, 84, 10), network.modelList.all.filterIsInstance<NeuronArray>().map { it.size })
    }

    @Test
    fun `layers changed by hand in the convolutional network dialog are the ones built, also after choosing the preset already shown`() {
        val panel = newPanel()
        val type = networkModelTypes.first { it.typeName == "cnn" }
        onSwing {
            val dialog = panel.createModelCreationDialog(type)
            val content = dialog.contentPane
            content.descendants<JButton>().first { it.text == "+ Add dense layer" }.doClick()
            content.descendants<JTextField>().first { it.text == "128" }.text = "7"
            content.descendants<JButton>().first { it.text == "Remove" }.doClick()
            // Choosing what is already chosen is still reported by the box as a choice
            content.descendants<JComboBox<*>>().first().selectedItem = CnnPreset.SMALL
            dialog.okButton.doClick()
        }
        val network = panel.network.allModels.single() as ConvolutionalNeuralNetwork
        assertEquals(listOf("Input", "Pool1", "Conv2", "Pool3"), network.modelList.all.filterIsInstance<TensorLayer>().map { it.label })
        assertEquals(listOf("Flatten", "Dense1", "Output"), network.modelList.all.filterIsInstance<NeuronArray>().map { it.label })
        assertEquals(7, network.modelList.all.filterIsInstance<NeuronArray>().first { it.label == "Dense1" }.size)
    }

    @Test
    fun `a convolutional network dialog with a field that is not a number says which and stays open`() {
        val panel = newPanel()
        val type = networkModelTypes.first { it.typeName == "cnn" }
        val problems = mutableListOf<String>()
        var closed = false
        onSwing {
            val dialog = panel.createModelCreationDialog(type) { problems += it }
            dialog.addCloseTask { closed = true }
            val content = dialog.contentPane
            content.descendants<JButton>().first { it.text == "+ Add dense layer" }.doClick()
            content.descendants<JTextField>().first { it.text == "128" }.text = "abc"
            dialog.okButton.doClick()
            content.descendants<JTextField>().first { it.text == "abc" }.text = "12"
            // The input shape is the first three fields
            content.descendants<JTextField>().first().text = "x"
            dialog.okButton.doClick()
        }
        assertEquals(listOf("Dense layer 1 needs a whole number of neurons.", "Invalid input shape."), problems)
        assertEquals(false, closed)
        assertTrue(panel.network.allModels.isEmpty())
    }

    @Test
    fun `the action for a kind with nothing to choose adds it at once, as one step that can be undone`() {
        val panel = newPanel()
        val network = panel.network
        val source = TensorLayer(TensorShape(2, 2, 1))
        runBlocking { network.addNetworkModel(source) }
        val flatten = panel.attachedModelActions(source).first { it.getValue(Action.NAME) == "Add flatten layer" }

        flatten.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, ""))
        awaitUntil { panel.undoManager.undoStack.isNotEmpty() }
        val connector = network.getModels<FlattenConnector>().single()
        assertSame(source, connector.source)
        assertEquals(4, network.getModels<NeuronArray>().single().size)

        runBlocking {
            withTimeout(30_000) {
                assertEquals("Add flatten layer from ${source.id}", panel.undoManager.undo()?.description)
            }
        }
        assertEquals(listOf<NetworkModel>(source), network.allModels.toList())
        assertTrue(source.outgoingFlattenConnectors.isEmpty())
    }

    @Test
    fun `nothing is made from a model that has left the network`() {
        val panel = newPanel()
        val network = panel.network
        val source = TensorLayer(TensorShape(2, 2, 1))
        val flatten = attachedModelTypes.first { it.typeName == "flatten" }
        runBlocking {
            network.addNetworkModel(source)
            network.deleteModels(listOf(source))
            assertTrue(panel.addAttachedModel(flatten, source).isEmpty())
        }
        assertTrue(source.outgoingFlattenConnectors.isEmpty())
        assertTrue(network.allModels.isEmpty())
        assertTrue(panel.undoManager.undoStack.isEmpty())
    }

    @Test
    fun `a model inside a subnetwork can be started from`() {
        val panel = newPanel()
        val network = panel.network
        val cnn = networkModelTypes.first { it.typeName == "cnn" }.newTemplate().create(network) as ConvolutionalNeuralNetwork
        val flatten = attachedModelTypes.first { it.typeName == "flatten" }
        val inside = cnn.modelList.all.filterIsInstance<TensorLayer>().first { it.label == "Input" }
        val added = runBlocking {
            network.addNetworkModel(cnn)
            panel.addAttachedModel(flatten, inside)
        }
        assertEquals(2, added.size)
        assertSame(inside, (added.last() as FlattenConnector).source)
    }

    @Test
    fun `a connector that fails while being made is taken off its source and the failure is passed on`() {
        var unhooked = false
        val failure = runCatching {
            connecting<NeuronArray>({ unhooked = true }) { throw IllegalStateException("No.") }
        }.exceptionOrNull()
        assertTrue(unhooked)
        assertEquals("No.", failure?.message)
        assertEquals(
            "A layer of that size is too large to make.",
            runCatching { sizedToFit { DoubleArray(-1) } }.exceptionOrNull()?.message
        )
    }

    @Test
    fun `nothing is added or recorded when what makes the models fails`() {
        val panel = newPanel()
        val failure = runCatching {
            runBlocking { panel.makeAndAddWithUndo("Add nothing") { throw IllegalStateException("No.") } }
        }.exceptionOrNull()
        assertEquals("No.", failure?.message)
        assertTrue(panel.network.allModels.isEmpty())
        assertTrue(panel.undoManager.undoStack.isEmpty())
    }

    @Test
    fun `a node's actions add each kind of model that starts from its model`() {
        val panel = newPanel()
        assertEquals(
            listOf("Add conv layer...", "Add pool layer...", "Add flatten layer"),
            panel.attachedModelActions(TensorLayer(TensorShape(4, 4, 1))).map { it.getValue(Action.NAME) }
        )
        assertEquals(
            listOf("Add outgoing neuron array..."),
            panel.attachedModelActions(NeuronArray(3)).map { it.getValue(Action.NAME) }
        )
    }

    @Test
    fun `accepting the dialog for a model that starts from another adds it with its connection, and undo takes both out`() {
        val panel = newPanel()
        val network = panel.network
        val source = TensorLayer(TensorShape(4, 4, 1))
        runBlocking { network.addNetworkModel(source) }
        val type = attachedModelTypes.first { it.typeName == "conv" }
        onSwing {
            val dialog = panel.createAttachedModelDialog(type, source)!!
            assertEquals("Add conv layer from ${source.displayName}", dialog.title)
            dialog.okButton.doClick()
        }
        val connector = network.getModels<ConvolutionConnector>().single()
        assertSame(source, connector.source)
        assertEquals(2, network.getModels<TensorLayer>().size)

        runBlocking {
            withTimeout(30_000) {
                assertEquals("Add conv layer from ${source.id}", panel.undoManager.undo()?.description)
            }
        }
        assertEquals(listOf(source), network.allModels.toList())
        assertTrue(source.outgoingTensorConnectors.isEmpty())
    }

    @Test
    fun `a dialog for a model that can't be made from its source says why and leaves the source as it was`() {
        val panel = newPanel()
        val source = TensorLayer(TensorShape(2, 2, 1))
        runBlocking { panel.network.addNetworkModel(source) }
        val type = AttachedModelType("fussy", "fussy layer", "a fussy layer", "a tensor layer", TensorLayer::class) {
            object : AttachedModelTemplate<TensorLayer> {
                override fun create(source: TensorLayer): List<NetworkModel> = throw IllegalArgumentException("Not from that.")
            }
        }
        val problems = mutableListOf<String>()
        var closed = false
        onSwing {
            val dialog = panel.createAttachedModelDialog(type, source) { problems += it }!!
            dialog.addCloseTask { closed = true }
            dialog.okButton.doClick()
        }
        assertEquals(listOf("Not from that."), problems)
        assertEquals(false, closed)
        assertEquals(listOf(source), panel.network.allModels.toList())
        assertTrue(source.outgoingTensorConnectors.isEmpty())
    }

    @Test
    fun `a creation dialog whose settings can't be used says why and stays open`() {
        var usable = false
        val type = NetworkModelType("fussy", "fussy array", "a fussy array") {
            object : NetworkModelTemplate {
                override fun create(network: Network): NetworkModel {
                    require(usable) { "Not like that." }
                    return NeuronArray(3)
                }
            }
        }
        val panel = newPanel()
        val problems = mutableListOf<String>()
        var closed = false
        val dialog = onSwing {
            panel.createModelCreationDialog(type) { problems += it }.apply { addCloseTask { closed = true } }
        }

        onSwing { dialog.okButton.doClick() }
        assertEquals(listOf("Not like that."), problems)
        assertEquals(false, closed)
        assertTrue(panel.network.allModels.isEmpty())
        assertTrue(panel.undoManager.undoStack.isEmpty())

        usable = true
        onSwing { dialog.okButton.doClick() }
        assertEquals(true, closed)
        assertEquals(1, panel.network.getModels<NeuronArray>().size)
        assertEquals(1, problems.size)
    }
}
