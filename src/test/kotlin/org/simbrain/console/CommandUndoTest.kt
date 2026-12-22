/**
 * Undo and redo from the command line. They work on the undo stack of the network's canvas, the one the GUI records
 * on, so each test gives the shell a real [NetworkPanel].
 */
package org.simbrain.console

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.ConvolutionConnector
import org.simbrain.network.core.Network
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.Synapse
import org.simbrain.network.core.SynapseGroup
import org.simbrain.network.core.TensorLayer
import org.simbrain.network.core.WeightMatrix
import org.simbrain.network.desktop.NetworkDesktopComponent
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.subnetworks.Hopfield
import org.simbrain.network.updaterules.SigmoidalRule
import org.simbrain.util.awaitUntil
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.gui.SimbrainDesktop
import javax.swing.SwingUtilities

class CommandUndoTest {

    private class Canvas(val shell: CommandShell, val panel: NetworkPanel) {
        val network: Network get() = panel.network
    }

    private fun shellWithCanvases(vararg names: String): List<Canvas> {
        val workspace = Workspace()
        val panels = names.associate { name ->
            val component = NetworkComponent(name)
            workspace.addWorkspaceComponent(component)
            lateinit var panel: NetworkPanel
            SwingUtilities.invokeAndWait { panel = NetworkPanel(component) }
            component to panel
        }
        val shell = CommandShell(workspace, networkPanel = { panels[it] })
        return panels.values.map { Canvas(shell, it) }
    }

    private fun shellWithCanvas() = shellWithCanvases("net1").single()

    private fun CommandShell.run(line: String) = runBlocking { withTimeout(30_000) { execute(line) } }

    private fun Network.ids(type: Class<out NetworkModel>) =
        allModels.filter { type.isInstance(it) }.mapNotNull { it.id }.sorted()

    @Test
    fun `undo takes back added neurons and redo brings them back under the same names`() {
        val (shell, network) = shellWithCanvas().let { it.shell to it.network }
        shell.run("add neurons 3 in=net1")

        assertEquals("Undid: Add 3 neuron(s)", shell.run("undo"))
        assertEquals(emptyList<String>(), network.ids(Neuron::class.java))

        assertEquals("Redid: Add 3 neuron(s)", shell.run("redo"))
        assertEquals(listOf("Neuron_1", "Neuron_2", "Neuron_3"), network.ids(Neuron::class.java))
    }

    @Test
    fun `undo takes back a subnetwork made from a template and redo brings it back whole`() {
        val (shell, network) = shellWithCanvas().let { it.shell to it.network }
        shell.run("add hopfield numNeurons=4 in=net1")
        val hopfield = network.allModels.filterIsInstance<Hopfield>().single()
        val parts = hopfield.modelList.all.mapNotNull { it.id }.sorted()

        assertEquals("Undid: Add Hopfield network", shell.run("undo"))
        assertEquals(emptyList<NetworkModel>(), network.allModels.toList())

        assertEquals("Redid: Add Hopfield network", shell.run("redo"))
        assertSame(hopfield, network.allModels.filterIsInstance<Hopfield>().single())
        assertEquals(parts, hopfield.modelList.all.mapNotNull { it.id }.sorted())
        assertEquals(4, hopfield.neuronGroup.neuronList.size)
    }

    @Test
    fun `a model added from another is taken back with its connection in one step, and redo hooks both up again`() {
        val (shell, network) = shellWithCanvas().let { it.shell to it.network }
        shell.run("add tensor height=4 width=4 label=image in=net1")
        val image = network.getModels<TensorLayer>().single()
        shell.run("add conv from=net1/image")

        assertEquals("Undid: Add conv layer from TensorLayer_1", shell.run("undo"))
        assertEquals(listOf<NetworkModel>(image), network.allModels.toList())
        assertTrue(image.outgoingTensorConnectors.isEmpty())

        assertEquals("Redid: Add conv layer from TensorLayer_1", shell.run("redo"))
        val convolution = network.getModels<ConvolutionConnector>().single()
        assertEquals(listOf<Any>(convolution), image.outgoingTensorConnectors.toList())
        assertEquals(listOf<Any>(convolution), (convolution.target as TensorLayer).incomingTensorConnectors.toList())
    }

    @Test
    fun `undoing an addition takes what was attached since with it and redo brings both back`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 2 in=net1")
        val (first, second) = network.getModels<Neuron>().toList()
        // Added behind the undo stack's back, as an edit that is not recorded would be
        runBlocking { network.addNetworkModel(Synapse(first, second)) }

        shell.run("undo")
        assertEquals(0, network.allModels.size)

        shell.run("redo")
        assertEquals(2, network.getModels<Neuron>().size)
        assertEquals(1, network.getModels<Synapse>().size)
        assertEquals("1", shell.run("get net1/Neuron_1 fanOut"))
    }

    @Test
    fun `undo restores a removed neuron along with the synapses that went with it`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 3 in=net1")
        shell.run("connect net1/Neuron_* net1/Neuron_* AllToAll")
        assertEquals(6, network.getModels<Synapse>().size)

        assertEquals("Removed 1 object(s).", shell.run("rm net1/Neuron_1"))
        assertEquals(2, network.getModels<Synapse>().size)

        assertEquals("Undid: Remove 1 object(s)", shell.run("undo"))
        assertEquals(3, network.getModels<Neuron>().size)
        assertEquals(6, network.getModels<Synapse>().size)
        assertEquals("2", shell.run("get net1/Neuron_1 fanOut"))
        assertEquals("2", shell.run("get net1/Neuron_1 fanIn"))

        assertEquals("Redid: Remove 1 object(s)", shell.run("redo"))
        assertEquals(listOf("Neuron_2", "Neuron_3"), network.ids(Neuron::class.java))
        assertEquals(2, network.getModels<Synapse>().size)
    }

    @Test
    fun `undo restores what set changed and redo sets the same random values again`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 4 in=net1")
        val neurons = network.getModels<Neuron>().toList()
        shell.run("set net1/Neuron_* activation=0.25")

        shell.run("set net1/Neuron_* activation=rand() bias=i")
        val randomActivations = neurons.map { it.activation }
        assertEquals(4, randomActivations.distinct().size)

        assertEquals("Undid: Set activation, bias", shell.run("undo"))
        assertEquals(List(4) { 0.25 }, neurons.map { it.activation })
        assertEquals(List(4) { 0.0 }, neurons.map { it.bias })

        assertEquals("Redid: Set activation, bias", shell.run("redo"))
        assertEquals(randomActivations, neurons.map { it.activation })
        assertEquals(listOf(0.0, 1.0, 2.0, 3.0), neurons.map { it.bias })
    }

    @Test
    fun `undo puts back the rule that set replaced and redo puts back the new one with its setting`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 1 in=net1")
        val neuron = network.getModels<Neuron>().single()
        val originalRule = neuron.updateRule

        shell.run("set net1/Neuron_1 updateRule=Sigmoidal updateRule.slope=2")
        val sigmoidal = neuron.updateRule

        shell.run("undo")
        assertSame(originalRule, neuron.updateRule)

        shell.run("redo")
        assertSame(sigmoidal, neuron.updateRule)
        assertEquals(2.0, (neuron.updateRule as SigmoidalRule).slope)
    }

    @Test
    fun `undoing a polarity gives the outgoing synapses back the strengths it rewrote`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 3 in=net1")
        shell.run("connect net1/Neuron_1 net1/Neuron_{2,3}")
        shell.run("set net1/* strength=-0.5 where type=Synapse")
        val synapses = network.getModels<Synapse>().toList()

        shell.run("set net1/Neuron_* polarity=Excitatory")
        assertEquals(listOf(0.5, 0.5), synapses.map { it.strength })

        shell.run("undo")
        assertEquals(listOf(-0.5, -0.5), synapses.map { it.strength })

        shell.run("redo")
        assertEquals(listOf(0.5, 0.5), synapses.map { it.strength })
    }

    @Test
    fun `undoing a change of rule gives the neuron back the state variables it had`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 1 in=net1 updateRule=Izhikevich")
        val neuron = network.getModels<Neuron>().single()
        val state = neuron.dataHolder

        shell.run("set net1/Neuron_1 updateRule=Linear")
        assertTrue(neuron.dataHolder !== state)

        shell.run("undo")
        assertSame(state, neuron.dataHolder)
    }

    @Test
    fun `a set too large for the history says it cannot be undone and leaves the history as it was`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 20 in=net1")
        // Room for about ten property changes
        canvas.panel.undoManager.maxBytes = 640

        assertEquals(
            "Set 20 objects.\nThis is too much to keep for undo in net1, so it can't be undone there.",
            shell.run("set net1/Neuron_* activation=0.5")
        )
        assertEquals("", shell.run("set net1/Neuron_1 bias=1"))

        assertEquals(listOf("Add 20 neuron(s)", "Set bias"), canvas.panel.undoManager.undoStack.map { it.description })
        assertEquals(0.5, network.getModels<Neuron>().first().activation)
    }

    @Test
    fun `a set that fails partway can be undone as far as it got`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 2 in=net1")
        val (first, second) = network.getModels<Neuron>().toList()
        shell.run("set net1/Neuron_1 updateRule=Sigmoidal")

        // Only a linear rule has a clipping type, so the first neuron skips it and the second stops at the bad value,
        // after its activation is set
        val output = shell.run("set net1/Neuron_* activation=0.5 updateRule.clippingType=Bogus")
        assertTrue(output.contains("Bogus"), output)
        assertEquals(listOf(0.5, 0.5), listOf(first.activation, second.activation))

        assertEquals("Undid: Set activation, updateRule.clippingType", shell.run("undo"))
        assertEquals(listOf(0.0, 0.0), listOf(first.activation, second.activation))
        assertTrue(first.updateRule is SigmoidalRule)
    }

    @Test
    fun `a removal cancelled partway can be undone as far as it got`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 200 in=net1")
        val neurons = network.getModels<Neuron>().toList()

        runBlocking {
            val removal = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { shell.execute("rm net1/Neuron_*") }
            // Neurons go last to first, so this cancels the removal about a quarter of the way through
            neurons[150].events.deleted.on(Dispatchers.Default) { removal.cancel() }
            removal.join()
        }
        val remaining = network.getModels<Neuron>().size
        assertTrue(remaining in 1..199, "$remaining neurons left")

        assertEquals("Undid: Remove ${200 - remaining} object(s)", shell.run("undo"))
        assertEquals(neurons.toSet(), network.getModels<Neuron>().toSet())

        shell.run("redo")
        assertEquals(remaining, network.getModels<Neuron>().size)
    }

    @Test
    fun `an undo asked for in the window while a removal runs waits and takes back the removal`() {
        val canvas = shellWithCanvas()
        val (shell, network, panel) = Triple(canvas.shell, canvas.network, canvas.panel)
        shell.run("add neurons 50 in=net1")
        val neurons = network.getModels<Neuron>().toList()

        runBlocking {
            var windowUndo: Job? = null
            // Fires once the removal is under way, with most of the neurons still to go
            neurons[40].events.deleted.on(Dispatchers.Default) {
                windowUndo = launch(Dispatchers.Default) { panel.undoManager.undo() }
            }
            withTimeout(30_000) { shell.execute("rm net1/Neuron_*") }
            awaitUntil { windowUndo != null }
            withTimeout(30_000) { windowUndo!!.join() }
        }

        assertEquals(neurons.toSet(), network.getModels<Neuron>().toSet())
        assertEquals(listOf("Add 50 neuron(s)"), panel.undoManager.undoStack.map { it.description })
        assertEquals(listOf("Remove 50 object(s)"), panel.undoManager.redoStack.map { it.description })
    }

    @Test
    fun `undoing a removal a second time restores what the redo took with it`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 2 in=net1")
        val (first, second) = network.getModels<Neuron>().toList()
        shell.run("rm net1/Neuron_1")
        shell.run("undo")
        // Attached behind the undo stack's back, as an edit that is not recorded would be
        runBlocking { network.addNetworkModel(Synapse(first, second)) }

        shell.run("redo")
        assertEquals(0, network.getModels<Synapse>().size)

        shell.run("undo")
        assertEquals(1, network.getModels<Synapse>().size)
        assertEquals("1", shell.run("get net1/Neuron_1 fanOut"))
    }

    @Test
    fun `undo removes a collection with its neurons and redo restores its members`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add collection numNeurons=4 in=net1 label=input")
        val added = network.getModels<NeuronCollection>().single()
        val members = added.neuronList.toList()

        assertEquals("Undid: Add neuron collection", shell.run("undo"))
        assertEquals(0, network.allModels.size)

        shell.run("redo")
        val collection = network.getModels<NeuronCollection>().single()
        assertSame(added, collection)
        assertEquals("input", collection.label)
        assertEquals(members, collection.neuronList.toList())
        assertEquals(members.toSet(), network.getModels<Neuron>().toSet())
    }

    @Test
    fun `several models added by one command are undone and redone together`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add collection 2 numNeurons=3 in=net1")
        shell.run("add hopfield 3 in=net1")
        assertEquals(3, network.allModels.filterIsInstance<Hopfield>().size)

        assertEquals("Undid: Add Hopfield network (3)", shell.run("undo"))
        assertEquals(0, network.allModels.filterIsInstance<Hopfield>().size)
        assertEquals(2, network.getModels<NeuronCollection>().size)

        assertEquals("Undid: Add neuron collection (2)", shell.run("undo"))
        assertEquals(0, network.allModels.size)

        shell.run("redo")
        assertEquals(2, network.getModels<NeuronCollection>().size)
        assertEquals(6, network.getModels<Neuron>().size)
    }

    @Test
    fun `undo removes the synapse group that connect made between collections and redo restores it`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add collection numNeurons=3 in=net1 label=left")
        shell.run("add collection numNeurons=3 in=net1 label=right")
        shell.run("connect net1/left net1/right")
        assertEquals(9, network.getModels<SynapseGroup>().single().synapses.size)

        assertEquals("Undid: Connect neuron collections", shell.run("undo"))
        assertEquals(0, network.getModels<SynapseGroup>().size)
        assertEquals(2, network.getModels<NeuronCollection>().size)

        shell.run("redo")
        assertEquals(9, network.getModels<SynapseGroup>().single().synapses.size)
    }

    @Test
    fun `undo removes the weight matrix that connect made between arrays and redo restores it`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add array numNodes=4 in=net1")
        shell.run("add array numNodes=2 in=net1")
        shell.run("connect net1/NeuronArray_1 net1/NeuronArray_2")
        val matrix = network.getModels<WeightMatrix>().single()

        assertEquals("Undid: Connect neuron arrays", shell.run("undo"))
        assertEquals(0, network.getModels<WeightMatrix>().size)

        shell.run("redo")
        assertSame(matrix, network.getModels<WeightMatrix>().single())
        assertTrue(matrix in network.getModels<NeuronArray>().first { it.id == "NeuronArray_1" }.outgoingConnectors)

        shell.run("undo")
        assertEquals("Undid: Add neuron array", shell.run("undo"))
        assertEquals(listOf("NeuronArray_1"), network.ids(NeuronArray::class.java))
    }

    @Test
    fun `connecting neurons that are already connected adds nothing and leaves nothing to undo`() {
        val canvas = shellWithCanvas()
        val (shell, network) = canvas.shell to canvas.network
        shell.run("add neurons 2 in=net1")
        assertEquals("Added 1 synapse(s).", shell.run("connect net1/Neuron_1 net1/Neuron_2"))

        assertEquals("Added 0 synapse(s).", shell.run("connect net1/Neuron_1 net1/Neuron_2"))
        assertEquals(2, canvas.panel.undoManager.undoStack.size)
        assertEquals(1, network.getModels<Synapse>().size)
        assertEquals("1", shell.run("get net1/Neuron_1 fanOut"))
    }

    @Test
    fun `commands and window actions undo in the order they were made whichever side undoes them`() {
        val canvas = shellWithCanvas()
        val (shell, network, panel) = Triple(canvas.shell, canvas.network, canvas.panel)
        shell.run("add neurons 2 in=net1")
        val (first, second) = network.getModels<Neuron>().toList()
        awaitUntil { panel.modelNodeMap.peek(first) != null }
        panel.selectionManager.set(listOf(panel.modelNodeMap.peek(first)!!))
        runBlocking { panel.deleteSelectedObjects() }
        shell.run("set net1/Neuron_2 activation=0.5")
        assertEquals(
            listOf("Add 2 neuron(s)", "Delete selected objects", "Set activation"),
            panel.undoManager.undoStack.map { it.description }
        )

        // The window's undo takes back the command
        runBlocking { panel.undoManager.undo() }
        assertEquals(0.0, second.activation)

        // The undo command takes back what was done in the window
        assertEquals("Undid: Delete selected objects", shell.run("undo"))
        assertEquals(listOf("Neuron_1", "Neuron_2"), network.ids(Neuron::class.java))

        runBlocking { panel.undoManager.undo() }
        assertEquals(0, network.allModels.size)
        assertEquals("Nothing to undo in net1.", shell.run("undo"))

        assertEquals("Redid: Add 2 neuron(s)", shell.run("redo"))
        runBlocking { panel.undoManager.redo() }
        assertEquals(listOf("Neuron_2"), network.ids(Neuron::class.java))
    }

    @Test
    fun `a new change discards what could be redone`() {
        val shell = shellWithCanvas().shell
        shell.run("add neurons 2 in=net1")
        shell.run("undo")
        shell.run("add neurons 1 in=net1")

        assertEquals("Nothing to redo in net1.", shell.run("redo"))
    }

    @Test
    fun `with several networks undo asks which unless one is named or entered`() {
        val (first, second) = shellWithCanvases("net1", "net2")
        val shell = first.shell
        shell.run("add neurons 1 in=net1")
        shell.run("add neurons 2 in=net2")

        assertEquals("Which network? Use cd or undo <network>.", shell.run("undo"))
        assertEquals("Which network? Use cd or redo <network>.", shell.run("redo"))

        assertEquals("Undid: Add 2 neuron(s)", shell.run("undo net2"))
        assertEquals(0, second.network.allModels.size)
        assertEquals(1, first.network.allModels.size)

        shell.run("cd net1")
        assertEquals("Undid: Add 1 neuron(s)", shell.run("undo"))
        assertEquals("Redid: Add 2 neuron(s)", shell.run("redo /net2"))
    }

    @Test
    fun `a change across networks is undone in each by itself`() {
        val (first, second) = shellWithCanvases("net1", "net2")
        val shell = first.shell
        shell.run("add neurons 1 in=net1")
        shell.run("add neurons 1 in=net2")
        shell.run("set ** activation=0.5 where type=Neuron")

        shell.run("undo net1")

        assertEquals(0.0, first.network.getModels<Neuron>().single().activation)
        assertEquals(0.5, second.network.getModels<Neuron>().single().activation)
    }

    @Test
    fun `undo says what it cannot act on`() {
        val shell = shellWithCanvas().shell
        shell.run("add timeseries plot1")

        assertEquals("Nothing to undo in net1.", shell.run("undo"))
        assertEquals("Nothing to redo in net1.", shell.run("redo"))
        assertEquals("Usage: undo [network]", shell.run("undo net1 net1"))
        assertEquals(
            "plot1 is not a network. undo acts on a whole network, as in undo net1.",
            shell.run("undo plot1")
        )
        shell.run("add neurons 1 in=net1")
        assertEquals(
            "Neuron_1 is not a network. redo acts on a whole network, as in redo net1.",
            shell.run("redo net1/Neuron_1")
        )
    }

    @Test
    fun `a network with no window has no history to undo and its commands still run`() {
        val workspace = Workspace()
        workspace.addWorkspaceComponent(NetworkComponent("net1"))
        val shell = CommandShell(workspace)

        assertEquals("Added Neuron_1 to Neuron_2.", shell.run("add neurons 2 in=net1"))
        assertEquals("Removed 1 object(s).", shell.run("rm net1/Neuron_1"))
        assertEquals("net1 has no window, which is where its undo history is kept.", shell.run("undo"))
    }

    @Test
    fun `at the desktop a command records on its network window's stack even while the window is hidden`() {
        SimbrainDesktop.workspace.clearWorkspace()
        val component = NetworkComponent("net1")
        SimbrainDesktop.workspace.addWorkspaceComponent(component)
        val panel = runBlocking { (SimbrainDesktop.getDesktopComponent(component) as NetworkDesktopComponent).networkPanel }
        val shell = CommandShell(SimbrainDesktop.workspace, SimbrainDesktop)
        component.isGuiOn = false

        shell.run("add neurons 2 in=net1")
        assertEquals(listOf("Add 2 neuron(s)"), panel.undoManager.undoStack.map { it.description })

        runBlocking { panel.undoManager.undo() }
        assertEquals(0, component.network.allModels.size)
        assertEquals("Redid: Add 2 neuron(s)", shell.run("redo"))
        assertEquals(2, component.network.getModels<Neuron>().size)
    }

    @Test
    fun `the selection of a hidden network window is not part of what is selected`() {
        SimbrainDesktop.workspace.clearWorkspace()
        val component = NetworkComponent("net1")
        SimbrainDesktop.workspace.addWorkspaceComponent(component)
        val panel = runBlocking { (SimbrainDesktop.getDesktopComponent(component) as NetworkDesktopComponent).networkPanel }
        val shell = CommandShell(SimbrainDesktop.workspace, SimbrainDesktop)
        shell.run("add neurons 1 in=net1")
        val neuron = component.network.getModels<Neuron>().single()
        awaitUntil { panel.modelNodeMap.peek(neuron) != null }
        panel.selectionManager.set(listOf(panel.modelNodeMap.peek(neuron)!!))
        assertEquals("Neuron_1", shell.run("ls @"))

        component.isGuiOn = false

        assertEquals("Nothing is selected.", shell.run("ls @"))
    }

    @Test
    fun `undo puts laid out neurons back and redo lays them out again`() {
        val (shell, network) = shellWithCanvas().let { it.shell to it.network }
        shell.run("add collection numNeurons=4 in=net1 label=left")
        val collection = network.getModels<NeuronCollection>().single()
        val layoutBefore = collection.layout
        val before = collection.neuronList.map { it.location }
        shell.run("layout net1/left line")
        val after = collection.neuronList.map { it.location }

        assertEquals("Undid: Lay out 4 neuron(s)", shell.run("undo"))
        assertEquals(before, collection.neuronList.map { it.location })
        assertSame(layoutBefore, collection.layout)

        assertEquals("Redid: Lay out 4 neuron(s)", shell.run("redo"))
        assertEquals(after, collection.neuronList.map { it.location })
        assertEquals("Line", collection.layout.name)
    }

    @Test
    fun `the undo and redo examples run in a network with a window`() {
        for (command in listOf("undo", "redo")) {
            for (example in workspaceCommands[command]!!.examples) {
                val shell = shellWithCanvas().shell
                // Leaves one change to undo and one to redo
                shell.run("add neurons 1 in=net1")
                shell.run("add neurons 1 in=net1")
                shell.run("undo")
                runBlocking { example.lines.forEach { withTimeout(30_000) { shell.executeOrThrow(it) } } }
            }
        }
    }
}
