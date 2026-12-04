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
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.networkModelTypes
import org.simbrain.network.subnetworks.Subnetwork
import org.simbrain.util.StandardDialog
import javax.swing.Action
import javax.swing.JMenu
import javax.swing.JMenuItem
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
            "Add neuron array...", "Add tensor layer...", "Add classifier...", "Add activation sequence...",
            "Add language model...", "Add tiny language model..."
        )
        assertEquals(expected, names.filter { it in expected })
        assertEquals(
            networkModelTypes.filterNot { it.isSubnetwork }.map { "Add ${it.label}..." },
            panel.networkActions.addModelActions.map { it.getValue(Action.NAME) }
        )
    }

    @Test
    fun `the subnetwork menu lists the kinds from the list among those built by hand, in alphabetical order`() {
        val panel = newPanel()
        assertEquals(
            listOf(
                "Backprop...", "BPTT (backprop through time)...", "Competitive network...",
                "Convolutional neural network...", "Feed forward network...", "Hopfield...",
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
            val model: NetworkModel = network.allModels.single()
            assertEquals(type.newTemplate().create(network)::class, model::class, type.typeName)
            val parts = (model as? Subnetwork)?.modelList?.all?.mapNotNull { it.id }?.sorted()

            runBlocking {
                withTimeout(30_000) {
                    assertEquals("Add ${type.label}", panel.undoManager.undo()?.description)
                    assertTrue(network.allModels.isEmpty(), type.typeName)
                    panel.undoManager.redo()
                }
            }
            assertSame(model, network.allModels.single(), type.typeName)
            assertEquals(parts, (model as? Subnetwork)?.modelList?.all?.mapNotNull { it.id }?.sorted(), type.typeName)
        }
    }
}
