package org.simbrain.console

import kotlinx.coroutines.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.ConvLayerTemplate
import org.simbrain.network.core.ConvolutionConnector
import org.simbrain.network.core.FlattenConnector
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.PoolingConnector
import org.simbrain.network.core.PoolingType
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.Padding
import org.simbrain.network.core.Synapse
import org.simbrain.network.core.TensorLayer
import org.simbrain.network.core.TensorShape
import org.simbrain.network.core.WeightMatrix
import org.simbrain.network.core.networkModelTypes
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.gui.dialogs.NetworkPreferences
import org.simbrain.network.smile.ClassifierNetwork
import org.simbrain.network.smile.SimbrainClassifier
import org.simbrain.network.smile.classifiers.KNNClassifier
import org.simbrain.network.smile.classifiers.SVMClassifier
import org.simbrain.network.subnetworks.BackpropNetwork
import org.simbrain.network.subnetworks.CompetitiveNetwork
import org.simbrain.network.subnetworks.ConvolutionalNeuralNetwork
import org.simbrain.network.subnetworks.FeedForward
import org.simbrain.network.subnetworks.Hopfield
import org.simbrain.network.updaterules.LinearRule
import org.simbrain.network.updaterules.SigmoidalRule
import org.simbrain.workspace.Workspace
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities
import kotlin.math.sqrt

class CommandShellTest {

    private fun shellWithNetwork(name: String = "net1"): CommandShell {
        val workspace = Workspace()
        val component = NetworkComponent(name)
        val source = Neuron().apply { activation = 0.75 }
        val target = Neuron()
        runBlocking { component.network.addNetworkModels(source, target, Synapse(source, target)) }
        workspace.addWorkspaceComponent(component)
        return CommandShell(workspace)
    }

    private fun CommandShell.run(line: String) = runBlocking { withTimeout(30_000) { execute(line) } }

    @Test
    fun `tokenize splits on whitespace and keeps quoted words together`() {
        assertEquals(listOf("ls", "my net/Neuron_1", "x"), tokenize("  ls  \"my net\"/Neuron_1   'x' "))
    }

    @Test
    fun `an unterminated quote is reported`() {
        assertEquals("Unterminated quote.", shellWithNetwork().run("ls \"net1"))
    }

    @Test
    fun `a blank line produces no output`() {
        assertEquals("", shellWithNetwork().run("   "))
    }

    @Test
    fun `an unknown command is reported`() {
        assertEquals("Unknown command: foo. Enter help for a list.", shellWithNetwork().run("foo"))
    }

    @Test
    fun `ls by itself lists workspace components`() {
        assertEquals("net1", shellWithNetwork().run("ls"))
    }

    @Test
    fun `ls on an empty workspace says so`() {
        assertEquals("(empty)", CommandShell(Workspace()).run("ls"))
    }

    @Test
    fun `ls of a network lists its models`() {
        assertEquals("Neuron_1  Neuron_2  Synapse_1", shellWithNetwork().run("ls net1").split("  ").sorted().joinToString("  "))
    }

    @Test
    fun `ls quotes names containing spaces`() {
        assertEquals("\"my net\"", shellWithNetwork("my net").run("ls"))
    }

    @Test
    fun `names containing spaces can be addressed with quotes`() {
        assertTrue(shellWithNetwork("my net").run("ls \"my net\"").contains("Neuron_1"))
    }

    @Test
    fun `names match regardless of case`() {
        assertTrue(shellWithNetwork().run("ls NET1").contains("Neuron_1"))
    }

    @Test
    fun `ls of something without contents lists the objects its properties hold, or points to show`() {
        val shell = shellWithNetwork()
        assertTrue("updateRule" in shell.run("ls net1/Neuron_1").split("  "), shell.run("ls net1/Neuron_1"))
        assertEquals("noiseGenerator", shell.run("ls net1/Neuron_1/updateRule"))
        assertEquals(
            "noiseGenerator has no contents. Use show to see its properties.",
            shell.run("ls net1/Neuron_1/updateRule/noiseGenerator")
        )
    }

    @Test
    fun `a missing path is reported`() {
        assertEquals("Not found: nope", shellWithNetwork().run("ls nope"))
    }

    @Test
    fun `show lists editable properties and connectivity for a neuron`() {
        val output = shellWithNetwork().run("show net1/Neuron_1")
        assertTrue(output.startsWith("Neuron_1 (Neuron)"), output)
        assertTrue(output.contains("activation: 0.75"), output)
        assertTrue(output.contains("updateRule: Linear"), output)
        assertTrue(output.contains("fanOut: 1"), output)
    }

    @Test
    fun `show gives the endpoints of a synapse`() {
        val output = shellWithNetwork().run("show net1/Synapse_1")
        assertTrue(output.contains("source: Neuron_1"), output)
        assertTrue(output.contains("target: Neuron_2"), output)
    }

    @Test
    fun `show of a network counts its models`() {
        val output = shellWithNetwork().run("show net1")
        assertTrue(output.contains("Neuron: 2"), output)
        assertTrue(output.contains("Synapse: 1"), output)
    }

    @Test
    fun `show by itself describes the workspace`() {
        val output = shellWithNetwork().run("show")
        assertTrue(output.contains("time: 0"), output)
        assertTrue(output.contains("components: 1"), output)
    }

    @Test
    fun `cd changes the prompt and makes paths relative`() {
        val shell = shellWithNetwork()
        assertEquals("", shell.run("cd net1"))
        assertEquals("net1> ", shell.prompt)
        assertTrue(shell.run("show Neuron_1").contains("activation: 0.75"))
    }

    @Test
    fun `cd up, to root, and with no argument return to the workspace`() {
        val shell = shellWithNetwork()
        for (back in listOf("cd ..", "cd /", "cd")) {
            shell.run("cd net1")
            shell.run(back)
            assertEquals("> ", shell.prompt, back)
        }
    }

    @Test
    fun `pwd prints the current location as a path that cd takes`() {
        val shell = shellWithNetwork()
        assertEquals("/", shell.run("pwd"))
        shell.run("cd net1/Neuron_1")
        assertEquals("/net1/Neuron_1", shell.run("pwd"))
        shell.run("cd")
        shell.run("cd /net1/Neuron_1")
        assertEquals("/net1/Neuron_1", shell.run("pwd"))
    }

    @Test
    fun `an absolute path works from inside a component`() {
        val shell = shellWithNetwork()
        shell.run("cd net1")
        assertEquals("net1", shell.run("ls /"))
    }

    @Test
    fun `cd goes into a neuron and its update rule, where get and set need no path`() {
        val shell = shellWithNetwork()
        assertEquals("", shell.run("cd net1/neuron_1"))
        assertEquals("net1/Neuron_1> ", shell.prompt)
        assertEquals("0.75", shell.run("get activation"))
        shell.run("set activation=0.5")
        assertEquals("0.5", shell.run("get activation"))

        shell.run("cd updateRule")
        assertEquals("net1/Neuron_1/updateRule> ", shell.prompt)
        assertEquals("", shell.run("set slope=3"))
        assertEquals("3", shell.run("get slope"))
        assertEquals("3", shell.run("get net1/Neuron_1 updateRule.slope"))
        assertEquals("1", shell.run("get ../../Neuron_2 updateRule.slope"))

        shell.run("cd ..")
        assertEquals("net1/Neuron_1> ", shell.prompt)
    }

    @Test
    fun `a location in an update rule follows the neuron when its rule is replaced`() {
        val shell = shellWithNetwork()
        shell.run("cd net1/Neuron_1/updateRule")
        shell.run("set net1/Neuron_1 updateRule=Sigmoidal")
        assertTrue(shell.run("show").startsWith("Neuron_1/updateRule (SigmoidalRule)"), shell.run("show"))
        shell.run("set slope=2")
        assertEquals("2", shell.run("get net1/Neuron_1 updateRule.slope"))
    }

    @Test
    fun `a pattern followed by a property reaches what it holds in each match`() {
        val shell = shellWithNetwork()
        assertEquals("Set 2 objects.", shell.run("set net1/Neuron_*/updateRule slope=2"))
        assertEquals("2", shell.run("get net1/Neuron_2 updateRule.slope"))
    }

    @Test
    fun `what a property holds is listed with the model it belongs to`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Neuron_2 updateRule.slope=3")
        assertEquals("Neuron_1/updateRule: 1\nNeuron_2/updateRule: 3", shell.run("get net1/Neuron_*/updateRule slope"))
        assertEquals("Neuron_1/updateRule  Neuron_2/updateRule", shell.run("ls net1/Neuron_*/updateRule"))
        assertEquals("Neuron_2/updateRule", shell.run("ls net1/Neuron_*/updateRule where slope>2"))
    }

    @Test
    fun `an object that several models share is listed for each of them`() {
        val shell = shellWithNetwork()
        shell.run("connect net1/Neuron_2 net1/Neuron_1")
        val (first, second) = shell.network().getModels<Synapse>().toList()
        assertSame(first.learningRule, second.learningRule)
        assertEquals("Synapse_1/learningRule  Synapse_2/learningRule", shell.run("ls net1/Synapse_*/learningRule"))
    }

    @Test
    fun `patterns and bare names do not reach into the properties of models`() {
        val shell = shellWithNetwork()
        assertEquals(setOf("Workspace", "net1", "Neuron_1", "Neuron_2", "Synapse_1"), shell.run("ls /**").split("  ").toSet())
        assertTrue(shell.run("show updateRule").startsWith("Not found: updateRule"), shell.run("show updateRule"))
        assertTrue(shell.run("show net1/Neuron_1/*").startsWith("Not found"), shell.run("show net1/Neuron_1/*"))
        assertTrue(shell.run("show **/updateRule").startsWith("Not found"), shell.run("show **/updateRule"))
        assertTrue(shell.run("show net1/**/Neuron_1/updateRule").startsWith("Neuron_1/updateRule (LinearRule)"))
    }

    @Test
    fun `what a property holds can't be removed or cleared`() {
        val shell = shellWithNetwork()
        assertEquals("updateRule can't be removed.", shell.run("rm net1/Neuron_1/updateRule"))
        assertEquals("updateRule can't be cleared.", shell.run("clear net1/Neuron_1/updateRule"))
    }

    @Test
    fun `get and set at the workspace still ask for a path`() {
        val shell = shellWithNetwork()
        assertEquals("Usage: get [path] <property>", shell.run("get activation"))
        assertEquals("Usage: set [path] key=value ...", shell.run("set activation=1"))
    }

    @Test
    fun `completion inside an object offers its properties`() {
        val shell = shellWithNetwork()
        assertEquals("cd net1/Neuron_1/updateRule ", shell.complete("cd net1/Neuron_1/upd").line)
        assertEquals("cd net1/Neuron_1 ", shell.complete("cd net1/Neuron_1").line)
        shell.run("cd net1/Neuron_1")
        assertEquals("cd updateRule ", shell.complete("cd upd").line)
        assertEquals("set updateRule=Sigmoidal ", shell.complete("set updateRule=Sigmoidal").line)
        assertEquals("set updateRule.slope=", shell.complete("set updateRule.sl").line)
        shell.run("cd updateRule")
        assertEquals("set slope=", shell.complete("set sl").line)
        assertEquals("get slope ", shell.complete("get sl").line)
        assertEquals("set slope=2 upperBound=", shell.complete("set slope=2 upper").line)
    }

    @Test
    fun `completion inside a network offers its properties before names from elsewhere`() {
        val shell = shellWithNetwork()
        shell.run("cd net1")
        val completion = shell.complete("set t")
        assertEquals("set time", completion.line)
        assertEquals(setOf("timeStep", "timeType"), completion.options.toSet())
        assertEquals("set Neuron_", shell.complete("set neu").line)
        shell.run("add collection numNeurons=2")
        assertEquals("set time", shell.complete("set t").line)
    }

    @Test
    fun `location falls back to the workspace when its component is removed`() {
        val shell = shellWithNetwork()
        shell.run("cd net1")
        shell.workspace.removeAllComponents()
        assertEquals("> ", shell.prompt)
    }

    @Test
    fun `run iterates the given number of times`() {
        val shell = shellWithNetwork()
        assertEquals("Ran 3 of 3 iterations. Time: 3", shell.run("run 3"))
        assertEquals(3, shell.workspace.time)
    }

    @Test
    fun `run rejects a bad iteration count`() {
        val shell = shellWithNetwork()
        for (bad in listOf("0", "-1", "abc")) {
            assertEquals("Iterations must be a positive whole number: $bad", shell.run("run $bad"))
        }
        assertEquals(0, shell.workspace.time)
    }

    @Test
    fun `run with no count continues until stop`() {
        val shell = shellWithNetwork()
        assertEquals("Running. Enter stop to halt.", shell.run("run"))
        runBlocking {
            withTimeout(30_000) {
                while (shell.workspace.time < 2) delay(5)
                shell.execute("stop")
                while (shell.workspace.updater.isRunning) delay(5)
            }
        }
        assertFalse(shell.workspace.updater.isRunning)
    }

    @Test
    fun `stop ends a counted run early`() {
        val shell = shellWithNetwork()
        val output = runBlocking {
            withTimeout(30_000) {
                val job = async(Dispatchers.Default) { shell.execute("run 100000000") }
                while (shell.workspace.time < 2) delay(5)
                shell.execute("stop")
                job.await()
            }
        }
        assertTrue(output.startsWith("Ran "), output)
        assertTrue(shell.workspace.time < 100_000_000)
    }

    @Test
    fun `help lists commands and describes one`() {
        val shell = shellWithNetwork()
        val listing = shell.run("help")
        listOf("ls", "cd", "show", "run", "stop", "help").forEach { assertTrue(listing.contains(it), it) }
        assertTrue(shell.run("help ls").startsWith("ls [path]"))
    }

    @Test
    fun `a unique command name completes with a trailing space`() {
        assertEquals("show ", shellWithNetwork().complete("sh").line)
    }

    @Test
    fun `several matching commands are offered`() {
        val completion = CommandShell(Workspace(), registry = commands {
            command("alpha", description = "") { "" }
            command("alps", description = "") { "" }
        }).complete("a")
        assertEquals("alp", completion.line)
        assertEquals(listOf("alpha", "alps"), completion.options)
    }

    @Test
    fun `a component completes with a slash and then into its contents`() {
        val shell = shellWithNetwork()
        assertEquals("ls net1/", shell.complete("ls ne").line)
        val completion = shell.complete("show net1/Neu")
        assertEquals("show net1/Neuron_", completion.line)
        assertEquals(listOf("net1/Neuron_1", "net1/Neuron_2"), completion.options.sorted())
    }

    @Test
    fun `a name containing spaces completes in quotes and can be continued`() {
        val shell = shellWithNetwork("my net")
        assertEquals("ls \"my net/\"", shell.complete("ls my").line)
        assertEquals(2, shell.complete("ls \"my net/\"Neu").options.size)
    }

    @Test
    fun `commands without path arguments do not complete paths`() {
        assertEquals("run ne", shellWithNetwork().complete("run ne").line)
    }

    private fun CommandShell.network() = networkComponents.first().network

    private fun CommandShell.neuron(id: String) = network().getModels<Neuron>().first { it.id == id }

    @Test
    fun `a comment line produces no output`() {
        assertEquals("", shellWithNetwork().run("  # ls net1"))
    }

    @Test
    fun `set changes a number`() {
        val shell = shellWithNetwork()
        assertEquals("", shell.run("set net1/Neuron_2 activation=0.5"))
        assertEquals(0.5, shell.neuron("Neuron_2").activation)
    }

    @Test
    fun `set applies to everything a pattern matches`() {
        val shell = shellWithNetwork()
        assertEquals("Set 2 objects.", shell.run("set net1/Neuron_* activation=0.25"))
        assertTrue(shell.network().getModels<Neuron>().all { it.activation == 0.25 })
    }

    @Test
    fun `set replaces an update rule by name and reaches into it`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Neuron_1 updateRule=Sigmoidal updateRule.slope=2")
        val rule = shell.neuron("Neuron_1").updateRule
        assertTrue(rule is SigmoidalRule, rule.toString())
        assertEquals(2.0, (rule as SigmoidalRule).slope)
    }

    @Test
    fun `set gives each object its own update rule`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Neuron_* updateRule=Sigmoidal")
        assertNotSame(shell.neuron("Neuron_1").updateRule, shell.neuron("Neuron_2").updateRule)
    }

    @Test
    fun `set accepts a dialog label`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Neuron_1 \"Update rule\"=Sigmoidal")
        assertTrue(shell.neuron("Neuron_1").updateRule is SigmoidalRule)
    }

    @Test
    fun `set handles booleans and enums`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Neuron_1 clamped=true polarity=Excitatory")
        assertTrue(shell.neuron("Neuron_1").clamped)
        assertEquals("Excitatory", shell.run("get net1/Neuron_1 polarity"))
    }

    @Test
    fun `set reports an unknown property, a bad number, and an unknown type`() {
        val shell = shellWithNetwork()
        assertEquals(
            "Neuron has no property nope. Use show to see its properties.",
            shell.run("set net1/Neuron_1 nope=1")
        )
        assertEquals("activation needs a number: abc", shell.run("set net1/Neuron_1 activation=abc"))
        assertEquals("Unknown value for updateRule: sig. Did you mean Sigmoidal?", shell.run("set net1/Neuron_1 updateRule=sig"))
        assertTrue(shell.run("set net1/Neuron_1 updateRule=zzz").startsWith("Unknown value for updateRule: zzz. Options:"))
    }

    @Test
    fun `get prints one value, or one per object`() {
        val shell = shellWithNetwork()
        assertEquals("0.75", shell.run("get net1/Neuron_1 activation"))
        assertEquals("Neuron_1: 0.75\nNeuron_2: 0", shell.run("get net1/Neuron_* activation"))
    }

    @Test
    fun `ls lists what a pattern matches`() {
        assertEquals("Neuron_1  Neuron_2", shellWithNetwork().run("ls net1/Neuron_*"))
    }

    @Test
    fun `ls filters with where`() {
        val shell = shellWithNetwork()
        assertEquals("Neuron_1", shell.run("ls net1 where activation>0.5"))
        assertEquals("Neuron_1", shell.run("ls net1 where activation > 0.5"))
        assertEquals("Synapse_1", shell.run("ls net1 where type=Synapse"))
        assertEquals("(empty)", shell.run("ls net1 where activation>5"))
    }

    @Test
    fun `a bad condition is reported`() {
        assertEquals("Nothing has a property called oops. Use show to see property names.", shellWithNetwork().run("ls net1 where oops"))
    }

    @Test
    fun `at refers to the selection`() {
        val workspace = Workspace()
        val component = NetworkComponent("net1")
        val neuron = Neuron().apply { activation = 0.5 }
        runBlocking { component.network.addNetworkModels(neuron) }
        workspace.addWorkspaceComponent(component)
        val shell = CommandShell(workspace, selectedModels = { listOf(neuron) })
        assertEquals("0.5", shell.run("get @ activation"))
        shell.run("set @ activation=1")
        assertEquals(1.0, neuron.activation)
    }

    @Test
    fun `at reports an empty selection`() {
        assertEquals("Nothing is selected.", shellWithNetwork().run("show @"))
    }

    @Test
    fun `add creates a named component`() {
        val shell = CommandShell(Workspace())
        assertEquals("Added net1.", shell.run("add network net1"))
        assertTrue(shell.workspace.getComponent("net1") is NetworkComponent)
    }

    @Test
    fun `rm star force removes every component`() {
        val shell = shellWithNetwork()
        shell.run("add network net2")
        shell.run("add neurons 2 in=net2")
        assertEquals("Removed 2 object(s).", shell.run("rm /* force"))
        assertTrue(shell.workspace.componentList.isEmpty())
    }

    @Test
    fun `net is short for network in add`() {
        val shell = CommandShell(Workspace())
        assertEquals("Added net1.", shell.run("add net net1"))
        assertTrue(shell.workspace.getComponent("net1") is NetworkComponent)
    }

    @Test
    fun `add refuses a duplicate name and an unknown type`() {
        val shell = shellWithNetwork()
        assertEquals("There is already a component named net1.", shell.run("add network net1"))
        assertTrue(shell.run("add zzz").startsWith("Unknown type: zzz. Types: neurons, collection"))
    }

    @Test
    fun `add neurons uses the only network and applies options`() {
        val shell = shellWithNetwork()
        assertEquals("Added Neuron_3 to Neuron_5.", shell.run("add neurons 3 updateRule=Sigmoidal"))
        assertEquals(5, shell.network().getModels<Neuron>().size)
        assertTrue(shell.neuron("Neuron_4").updateRule is SigmoidalRule)
    }

    @Test
    fun `add neurons adds nothing when an option is bad`() {
        val shell = shellWithNetwork()
        shell.run("add neurons 3 nope=1")
        assertEquals(2, shell.network().getModels<Neuron>().size)
    }

    @Test
    fun `add neurons asks which network when there are several`() {
        val shell = shellWithNetwork()
        shell.run("add network net2")
        assertEquals("Which network? Use cd or in=<network>.", shell.run("add neurons 2"))
        shell.run("add neurons 2 in=net2")
        assertEquals(2, (shell.workspace.getComponent("net2") as NetworkComponent).network.getModels<Neuron>().size)
    }

    @Test
    fun `add with the count first or a to clause suggests the supported form and adds nothing`() {
        val shell = shellWithNetwork()
        assertEquals("Did you mean: add neurons 3", shell.run("add 3 neurons"))
        assertEquals("Did you mean: add neurons 3 in=net1", shell.run("add 3 neurons to net1"))
        assertEquals("Did you mean: add collection 3 in=net1 label=input", shell.run("add collection 3 into net1 label=input"))
        assertEquals(2, shell.network().getModels<Neuron>().size)
    }

    @Test
    fun `spaces around an equals sign are removed in the suggested form`() {
        val shell = shellWithNetwork()
        assertEquals("Did you mean: add neurons 3 in=net1", shell.run("add neurons 3 in = net1"))
        assertEquals("Did you mean: set net1/Neuron_1 activation=1", shell.run("set net1/Neuron_1 activation= 1"))
    }

    @Test
    fun `set changes a network's own properties`() {
        val shell = shellWithNetwork()
        shell.run("set net1 timeStep=0.5")
        assertEquals(0.5, shell.network().timeStep)
    }

    @Test
    fun `add makes every kind of model that is created from a template`() {
        // A language model needs weights on the machine
        for (type in networkModelTypes.filterNot { it.typeName == "languagemodel" }) {
            val shell = shellWithNetwork()
            val before = shell.network().allModels.toSet()
            val result = shell.run("add ${type.typeName}")
            // A collection brings its neurons with it
            val added = (shell.network().allModels - before).single { it !is Neuron }
            assertEquals("Added ${added.id}.", result, type.typeName)
            assertEquals(type.newTemplate().create(shell.network())::class, added::class, type.typeName)
        }
    }

    @Test
    fun `a number after the type is how many models to add`() {
        val shell = shellWithNetwork()
        assertEquals("Added NeuronArray_1 to NeuronArray_3.", shell.run("add array 3 numNodes=4 label=layer"))
        val arrays = shell.network().getModels<NeuronArray>().toList()
        assertEquals(listOf(4, 4, 4), arrays.map { it.size })
        assertEquals(listOf("layer", "layer", "layer"), arrays.map { it.label })
        assertEquals(3, arrays.map { it.location }.distinct().size)

        assertEquals("Added Hopfield_1 to Hopfield_2.", shell.run("add hopfield 2 numNeurons=9"))
        val (first, second) = shell.network().allModels.filterIsInstance<Hopfield>()
        assertFalse(first.neuronGroup.bound.intersects(second.neuronGroup.bound))
        assertNotSame(first.neuronGroup.layout, second.neuronGroup.layout)

        assertEquals("Count must be a positive whole number: 0", shell.run("add neurons 0"))
        assertEquals("Expected one number, for how many to add.", shell.run("add neurons 2 3"))
    }

    @Test
    fun `collections added together each keep their neurons arranged and apart from the others`() {
        val shell = shellWithNetwork()
        assertEquals(
            "Added NeuronCollection_1 to NeuronCollection_2.",
            shell.run("add collection 2 numNeurons=4 layout=line activation=i")
        )
        val (first, second) = shell.network().getModels<NeuronCollection>().toList()
        for (collection in listOf(first, second)) {
            assertEquals(4, collection.neuronList.size)
            assertEquals(1, collection.neuronList.map { it.y }.distinct().size)
            assertEquals(4, collection.neuronList.map { it.x }.distinct().size)
            assertEquals(listOf(0.0, 1.0, 2.0, 3.0), collection.neuronList.map { it.activation })
        }
        assertFalse(first.bound.intersects(second.bound))
    }

    @Test
    fun `i in a setting is the position of the model among those added`() {
        val shell = shellWithNetwork()
        shell.run("add array 3 numNodes=(i+1)*2")
        assertEquals(listOf(2, 4, 6), shell.network().getModels<NeuronArray>().map { it.size })
    }

    @Test
    fun `a plural names its type, and a number before the type is pointed out`() {
        val shell = shellWithNetwork()
        assertEquals("Added Hopfield_1 to Hopfield_2.", shell.run("add hopfields 2"))
        assertEquals("Added NeuronArray_1.", shell.run("add arrays"))
        assertEquals("Did you mean: add arrays 3", shell.run("add 3 arrays"))
        assertEquals("Did you mean: add hopfield 2 in=net1", shell.run("add 2 hopfield to net1"))
        assertEquals("add hopfields 2 numNeurons=", shell.complete("add hopfields 2 numN").line)
        // A type whose own name ends in s is taken as it is
        assertEquals("Added TimeSeriesPlot 1.", shell.run("add timeseries"))
        assertTrue(shell.run("add widgets 2").startsWith("Unknown type: widgets."))
    }

    @Test
    fun `a number after a component type is how many to add, and a word is the name of one`() {
        val shell = shellWithNetwork()
        assertTrue(shell.run("add network 2").startsWith("Added "))
        assertEquals(3, shell.networkComponents.size)
        assertEquals("Added mine.", shell.run("add networks mine"))
        assertEquals(4, shell.networkComponents.size)
        assertEquals("Count must be a positive whole number: 0", shell.run("add network 0"))
        assertEquals(4, shell.networkComponents.size)

        shell.run("add network 2 timeStep=0.1*(i+1)")
        assertEquals(listOf(0.1, 0.2), shell.networkComponents.takeLast(2).map { it.network.timeStep })
        // Words inside a quoted name are not taken for where to add
        shell.run("add network \"plot in progress\"")
        assertEquals("There is already a component named plot in progress.", shell.run("add network \"plot in progress\""))
    }

    @Test
    fun `add makes a layered network from the size of each layer, with the usual types`() {
        val shell = shellWithNetwork()
        shell.run("add feedforward layers=4,6,2")
        val layers = shell.network().allModels.filterIsInstance<FeedForward>().single().layerList
        assertEquals(listOf(4, 6, 2), layers.map { it.size })
        assertEquals(listOf(LinearRule::class, SigmoidalRule::class, SigmoidalRule::class), layers.map { it.updateRule::class })
    }

    @Test
    fun `add gives a layer the type written after its size, and each layer a rule of its own`() {
        val shell = shellWithNetwork()
        shell.run("add backprop layers=3,4:Sigmoid,5,2:linear")
        val network = shell.network().allModels.filterIsInstance<BackpropNetwork>().single()
        val rules = network.layerList.map { it.updateRule }
        assertEquals(listOf(3, 4, 5, 2), network.layerList.map { it.size })
        assertEquals(
            listOf(LinearRule::class, SigmoidalRule::class, SigmoidalRule::class, LinearRule::class),
            rules.map { it::class }
        )
        assertEquals(rules.size, rules.distinctBy { System.identityHashCode(it) }.size)
    }

    @Test
    fun `layers that can't be used are refused with what is wrong`() {
        val shell = shellWithNetwork()
        val before = shell.network().allModels.toSet()
        assertEquals("A layered network needs at least 2 layers.", shell.run("add feedforward layers=4"))
        assertEquals("A layer needs at least one neuron.", shell.run("add feedforward layers=4,0"))
        assertEquals("Unknown layer type: relu. Options: linear, sigmoid", shell.run("add feedforward layers=4:relu,2"))
        assertEquals(
            "A layer is written as its number of neurons, with a type if wanted, as in 6 or 6:sigmoid: six",
            shell.run("add feedforward layers=4,six")
        )
        val noneEmpty = "Layers are written with a comma between them and none left empty, as in 4,6:sigmoid,2."
        assertEquals(noneEmpty, shell.run("add feedforward layers=4,,2"))
        assertEquals(noneEmpty, shell.run("add feedforward layers=4,6,"))
        assertEquals(noneEmpty, shell.run("add feedforward layers="))
        assertEquals(
            "A layer type is missing after the colon in 4:. Options: linear, sigmoid",
            shell.run("add feedforward layers=4:,2")
        )
        assertEquals(
            "Expected one number, for how many to add. feedforward takes its settings by name, as in key=value. Settings, with their defaults: " +
                "layers=5:linear,5:sigmoid,5:sigmoid. A label and other properties of the model itself can be given too.",
            shell.run("add feedforward 4 6 2")
        )
        assertEquals(before, shell.network().allModels.toSet())
    }

    @Test
    fun `add sets what its template describes by name and the rest on the model`() {
        val shell = shellWithNetwork()
        assertEquals("Added TensorLayer_1.", shell.run("add tensor height=4 width=5 channels=2 label=image"))
        val tensor = shell.network().getModels<TensorLayer>().single()
        assertEquals(TensorShape(4, 5, 2), tensor.shape)
        assertEquals("image", tensor.label)
    }

    @Test
    fun `add takes a kind of model by its label in full`() {
        val shell = shellWithNetwork()
        shell.run("add \"tensor layer\" height=3")
        assertEquals(3, shell.network().getModels<TensorLayer>().single().shape.height)
    }

    @Test
    fun `a layout given to add hopfield arranges its neurons`() {
        val shell = shellWithNetwork()
        shell.run("add hopfield numNeurons=4 layout=line")
        val neurons = shell.network().allModels.filterIsInstance<Hopfield>().single().neuronGroup.neuronList
        assertEquals(4, neurons.size)
        assertEquals(1, neurons.map { it.y }.distinct().size, "a line has one row")
        assertEquals(4, neurons.map { it.x }.distinct().size)
    }

    @Test
    fun `add names the settings there are when given one that is not`() {
        val shell = shellWithNetwork()
        val settings = "Settings, with their defaults: numNeurons=36 layout=Grid. A label and other properties of the model itself can be given too."
        assertEquals("hopfield has no setting size. $settings", shell.run("add hopfield size=9"))
        assertEquals(
            "Count must be a positive whole number: nine. hopfield takes its settings by name, as in key=value. $settings",
            shell.run("add hopfield nine")
        )
        assertEquals(0, shell.network().allModels.filterIsInstance<Hopfield>().size)
    }

    @Test
    fun `add reports settings that do not describe a model that can be made`() {
        val shell = shellWithNetwork()
        assertEquals(
            "Embedding dimension (20) must be a multiple of attention heads (3).",
            shell.run("add tinylanguagemodel embedDim=20 numHeads=3")
        )
        assertEquals(3, shell.network().allModels.size)
    }

    @Test
    fun `add completes kinds of model, their settings, and values that are chosen from a list`() {
        val shell = shellWithNetwork()
        assertEquals("add hopfield ", shell.complete("add hop").line)
        assertEquals(listOf("numNeurons", "layout", "label", "in"), shell.complete("add hopfield ").options)
        assertEquals("add hopfield numNeurons=4 la", shell.complete("add hopfield numNeurons=4 la").line)
        assertEquals(listOf("layout", "label"), shell.complete("add hopfield numNeurons=4 la").options)
        assertEquals("add hopfield layout=Line ", shell.complete("add hopfield layout=li").line)
        assertEquals("add tensor label=", shell.complete("add tensor lab").line)
    }

    @Test
    fun `add completes the values of a nested setting for the type chosen earlier on the line`() {
        val shell = shellWithNetwork()
        assertEquals(
            "add hopfield layout=line layout.orientation=Vertical ",
            shell.complete("add hopfield layout=line layout.orientation=v").line
        )
        // The classifier chosen has no kernel, though the default one does
        val line = "add classifier classifierType=KNNClassifier classifierType.kernelType=g"
        assertEquals(line, shell.complete(line).line)
        assertEquals(emptyList<String>(), shell.complete(line).options)
    }

    @Test
    fun `a setting of an object chosen earlier on the line is set on that object`() {
        val shell = shellWithNetwork()
        shell.run("add hopfield numNeurons=3 layout=line layout.spacing=20")
        val xs = shell.network().allModels.filterIsInstance<Hopfield>().single().neuronGroup.neuronList.map { it.x }.sorted()
        assertEquals(listOf(20.0, 20.0), xs.zipWithNext { a, b -> b - a })
    }

    @Test
    fun `settings of the kind of classifier reach the classifier that is made`() {
        val shell = shellWithNetwork()
        fun classifierOf(line: String): SimbrainClassifier {
            val before = shell.network().allModels.toSet()
            shell.run(line)
            return ((shell.network().allModels - before).single() as ClassifierNetwork).classifier
        }
        assertEquals(3, (classifierOf("add classifier nout=4 classifierType=KNNClassifier classifierType.k=3") as KNNClassifier).k)
        // Left alone, K follows the number of classes
        assertEquals(4, (classifierOf("add classifier nout=4 classifierType=KNNClassifier") as KNNClassifier).k)
        val svm = classifierOf("add classifier classifierType.kernelType=linear classifierType.C=10") as SVMClassifier
        assertEquals(SVMClassifier.KernelType.Linear, svm.kernelType)
        assertEquals(10.0, svm.C)
    }

    @Test
    fun `add cnn makes the whole pipeline of its preset for the input and outputs given`() {
        val shell = shellWithNetwork()
        shell.run("add cnn height=8 width=8 channels=3 outputs=4")
        val small = shell.network().allModels.filterIsInstance<ConvolutionalNeuralNetwork>().single()
        assertEquals(TensorShape(8, 8, 3), small.inputTensorLayer.shape)
        assertEquals(
            listOf(TensorShape(8, 8, 8), TensorShape(4, 4, 8), TensorShape(4, 4, 16), TensorShape(2, 2, 16)),
            small.modelList.all.filterIsInstance<TensorLayer>().filterNot { it === small.inputTensorLayer }.map { it.shape }
        )
        assertEquals(listOf(64, 4), small.modelList.all.filterIsInstance<NeuronArray>().map { it.size })

        shell.run("add cnn preset=lenet")
        val lenet = shell.network().allModels.filterIsInstance<ConvolutionalNeuralNetwork>().first { it !== small }
        assertEquals(listOf(400, 120, 84, 10), lenet.modelList.all.filterIsInstance<NeuronArray>().map { it.size })
        assertEquals(
            listOf("Input", "Conv1", "Pool2", "Conv3", "Pool4"),
            lenet.modelList.all.filterIsInstance<TensorLayer>().map { it.label }
        )
    }

    @Test
    fun `add cnn with an input too small for its layers says which layer can't be made`() {
        val shell = shellWithNetwork()
        val before = shell.network().allModels.toSet()
        assertTrue(shell.run("add cnn preset=lenet height=8 width=8").startsWith("Tensor layer 3 can't be made: "))
        assertEquals(before, shell.network().allModels.toSet())
        assertEquals("add cnn preset=LeNet ", shell.complete("add cnn preset=le").line)
    }

    @Test
    fun `add from a tensor layer makes the layer it feeds and connects the two`() {
        val shell = shellWithNetwork()
        shell.run("add tensor height=8 width=8 channels=1 label=image")
        val image = shell.network().getModels<TensorLayer>().single()
        image.setLocation(100.0, 500.0)

        assertEquals(
            "Added TensorLayer_2 and ConvolutionConnector_1.",
            shell.run("add conv from=net1/image numFilters=4 kernelSize=3 padding=valid label=features")
        )
        val features = shell.network().getModels<TensorLayer>().first { it.label == "features" }
        assertEquals(TensorShape(6, 6, 4), features.shape)
        assertEquals(100.0 to 100.0, features.locationX to features.locationY)
        val convolution = shell.network().getModels<ConvolutionConnector>().single()
        assertSame(image, convolution.source)
        assertSame(features, convolution.target)

        shell.run("add pool from=net1/features poolingType=average label=pooled")
        val pooling = shell.network().getModels<PoolingConnector>().single()
        assertEquals(PoolingType.AVERAGE, pooling.poolingType)
        assertEquals(TensorShape(3, 3, 4), (pooling.target as TensorLayer).shape)

        assertEquals("Added NeuronArray_1 and FlattenConnector_1.", shell.run("add flatten from=net1/pooled"))
        assertEquals(36, shell.network().getModels<NeuronArray>().single().size)
        assertSame(pooling.target, shell.network().getModels<FlattenConnector>().single().source)
    }

    @Test
    fun `add array from an array makes one of the size given that the first feeds`() {
        val shell = shellWithNetwork()
        shell.run("add array numNodes=6")
        shell.run("add array numNodes=4 from=net1/NeuronArray_1 label=out")
        val (first, second) = shell.network().getModels<NeuronArray>().sortedBy { it.id }
        assertEquals(4, second.size)
        assertEquals("out", second.label)
        val weights = shell.network().getModels<WeightMatrix>().single()
        assertSame(first, weights.source)
        assertSame(second, weights.target)

        // Left to itself the new array is half the size of the one it comes from
        shell.run("add array from=net1/out")
        assertEquals(2, shell.network().getModels<NeuronArray>().first { it.id == "NeuronArray_3" }.size)
    }

    @Test
    fun `add from a model that can't be started from is refused and leaves that model as it was`() {
        val shell = shellWithNetwork()
        shell.run("add tensor height=4 width=4 label=image")
        shell.run("add array numNodes=6")
        val image = shell.network().getModels<TensorLayer>().single()
        val before = shell.network().allModels.toSet()

        assertEquals("conv starts from a tensor layer: add conv from=<path>", shell.run("add conv"))
        assertEquals(
            "conv starts from a tensor layer, which NeuronArray_1 is not.", shell.run("add conv from=net1/NeuronArray_1")
        )
        assertEquals(
            "hopfield does not start from another model. Those that do: conv, pool, flatten, array",
            shell.run("add hopfield from=net1/image")
        )
        assertEquals(
            "conv has no setting size. Settings, with their defaults: kernelSize=3 numFilters=8 stride=1 " +
                "padding=\"Same (padded)\" activation=RELU. A label and other properties of the model itself can be given too.",
            shell.run("add conv from=net1/image size=3")
        )
        assertEquals(
            "What starts from another model is added one at a time, so from= takes no count. flatten takes its " +
                "settings by name, as in key=value. It has no settings, though a label and other properties of the " +
                "model itself can be given.",
            shell.run("add flatten 3 from=net1/image")
        )
        assertEquals(before, shell.network().allModels.toSet())
        assertTrue(image.outgoingTensorConnectors.isEmpty())
    }

    @Test
    fun `add completes from and then the settings for what it starts from`() {
        val shell = shellWithNetwork()
        shell.run("add tensor height=4 width=4 label=image")
        shell.run("add array numNodes=6")
        assertEquals("add conv from=", shell.complete("add conv ").line)
        assertEquals("add conv from=net1/TensorLayer_1 ", shell.complete("add conv from=net1/Tens").line)
        assertEquals(
            listOf("kernelSize", "numFilters", "stride", "padding", "activation", "label"),
            shell.complete("add conv from=net1/image ").options
        )
        assertEquals("add pool from=net1/image poolingType=AVERAGE ", shell.complete("add pool from=net1/image poolingType=a").line)
        assertEquals("add flatten from=net1/image label=", shell.complete("add flatten from=net1/image ").line)
        assertTrue("numNodes" in shell.complete("add array from=net1/NeuronArray_1 ").options)
    }

    @Test
    fun `completion does not offer from and in together, or a model that can't be started from`() {
        val shell = shellWithNetwork()
        shell.run("add tensor height=4 width=4 label=image")
        shell.run("add array numNodes=6")
        fun unchanged(line: String) = assertEquals(line, shell.complete(line).line, line)
        unchanged("add array 3 in=net1 ")
        unchanged("add conv from=net1/TensorLayer_1 in=")
        unchanged("add conv in=")
        unchanged("add conv from=net1/NeuronA")
        assertEquals("add array from=net1/NeuronArray_1 ", shell.complete("add array from=net1/NeuronA").line)
        assertEquals("add array 3 in=net1 ", shell.complete("add array 3 in=ne").line)
    }

    @Test
    fun `from is taken however its letters are cased`() {
        val shell = shellWithNetwork()
        shell.run("add tensor height=4 width=4 label=image")
        assertEquals("Added TensorLayer_2 and ConvolutionConnector_1.", shell.run("add conv From=net1/image"))
        assertEquals("add pool FROM=net1/image poolSize=", shell.complete("add pool FROM=net1/image poolS").line)
    }

    @Test
    fun `the size of an array added from another is checked as it is for any array`() {
        val shell = shellWithNetwork()
        shell.run("add array numNodes=6")
        val first = shell.network().getModels<NeuronArray>().single()
        val before = shell.network().allModels.toSet()
        val oneAtATime = "What starts from another model is added one at a time, so from= takes no count. array takes " +
            "its settings by name, as in key=value. Settings, with their defaults: numNodes=3. A label and other " +
            "properties of the model itself can be given too."
        assertEquals(oneAtATime, shell.run("add array 2 from=net1/NeuronArray_1"))
        assertEquals(oneAtATime, shell.run("add array 2 numNodes=5 from=net1/NeuronArray_1"))
        assertEquals("A neuron array needs 1 or more nodes.", shell.run("add array numNodes=0 from=net1/NeuronArray_1"))
        assertEquals("A neuron array needs 1 or more nodes.", shell.run("add array numNodes=0"))
        assertEquals(before, shell.network().allModels.toSet())
        assertTrue(first.outgoingConnectors.isEmpty())
    }

    @Test
    fun `a layer too large to make is refused and nothing is left hooked to the model it would start from`() {
        val shell = shellWithNetwork()
        shell.run("add tensor height=1 width=1 label=dot")
        val dot = shell.network().getModels<TensorLayer>().single()
        val before = shell.network().allModels.toSet()
        assertEquals(
            "A layer of that size is too large to make.",
            shell.run("add conv from=net1/dot kernelSize=46341 numFilters=1")
        )
        // A count of weights that wraps around to nothing
        assertEquals(
            "A layer of that size is too large to make.",
            shell.run("add conv from=net1/dot kernelSize=32768 numFilters=4")
        )
        assertTrue(dot.outgoingTensorConnectors.isEmpty())
        assertEquals(before, shell.network().allModels.toSet())

        // A layer with more values than an array holds
        shell.run("add tensor height=28 width=28 label=image")
        val image = shell.network().getModels<TensorLayer>().first { it.label == "image" }
        assertEquals(
            "A layer of that size is too large to make.",
            shell.run("add conv from=net1/image numFilters=3000000")
        )
        assertTrue(image.outgoingTensorConnectors.isEmpty())
    }

    @Test
    fun `a pooling layer can be added to a tensor layer one cell high`() {
        val shell = shellWithNetwork()
        shell.run("add tensor height=1 width=8 label=row")
        assertEquals("Added TensorLayer_2 and PoolingConnector_1.", shell.run("add pool from=net1/row"))
        val pooled = shell.network().getModels<TensorLayer>().first { it.id == "TensorLayer_2" }
        assertEquals(TensorShape(1, 4, 1), pooled.shape)
    }

    @Test
    fun `completion offers the settings of an array with or without a count or a model to start from`() {
        val shell = shellWithNetwork()
        shell.run("add array numNodes=6")
        assertEquals(listOf("numNodes", "label", "in", "from"), shell.complete("add array ").options)
        // What starts from another model is added one at a time
        assertEquals(listOf("numNodes", "label", "in"), shell.complete("add arrays 3 ").options)
        assertEquals("add conv 2 ", shell.complete("add conv 2 ").line)
        assertEquals(listOf("numNodes", "label"), shell.complete("add array from=net1/NeuronArray_1 ").options)
        assertEquals("add collection numNeurons=", shell.complete("add collection numN").line)
    }

    @Test
    fun `an enum value can be given as the name of its constant or as it is shown`() {
        val template = ConvLayerTemplate()
        assign(template, "padding", "valid")
        assertEquals(Padding.VALID, template.padding)
        assign(template, "padding", "same")
        assertEquals(Padding.SAME, template.padding)
        assign(template, "padding", Padding.VALID.toString())
        assertEquals(Padding.VALID, template.padding)
    }

    @Test
    fun `add completes the network after in=`() {
        val shell = shellWithNetwork()
        assertEquals("add neurons 10 in=net1 ", shell.complete("add neurons 10 in=Ne").line)
    }

    @Test
    fun `a suggested correction runs`() {
        val shell = shellWithNetwork()
        val suggested = shell.run("add 3 neurons to net1").removePrefix("Did you mean: ")
        assertEquals("Added Neuron_3 to Neuron_5.", shell.run(suggested))
    }

    @Test
    fun `a failing line with no correction keeps its own problem`() {
        assertEquals("Count must be a positive whole number: x", shellWithNetwork().run("add neurons x"))
    }

    @Test
    fun `add neurons reports a missing network`() {
        assertEquals("There is no network. Use add network.", CommandShell(Workspace()).run("add neurons 2"))
    }

    @Test
    fun `a collection can be labelled, reached by label, and given a rule`() {
        val shell = shellWithNetwork()
        assertEquals("Added NeuronCollection_1.", shell.run("add collection numNeurons=3 label=input updateRule=Sigmoidal"))
        assertEquals(3, shell.run("ls net1/input").split("  ").size)
        assertTrue(shell.network().getModels<NeuronCollection>().single().neuronList.all { it.updateRule is SigmoidalRule })
    }

    @Test
    fun `connect links two neurons with the given strength`() {
        val shell = shellWithNetwork()
        assertEquals("Added 1 synapse(s).", shell.run("connect net1/Neuron_2 net1/Neuron_1 strength=0.5"))
        val synapse = shell.neuron("Neuron_1").fanInUnsafe.single()
        assertEquals(0.5, synapse.strength)
    }

    @Test
    fun `connect makes a synapse group between collections`() {
        val shell = shellWithNetwork()
        shell.run("add collection numNeurons=2 label=a")
        shell.run("add collection numNeurons=3 label=b")
        assertEquals("Added SynapseGroup_1 with 6 synapse(s).", shell.run("connect net1/a net1/b"))
    }

    @Test
    fun `connect accepts a strategy`() {
        val shell = shellWithNetwork()
        shell.run("add collection numNeurons=3 label=a")
        shell.run("add collection numNeurons=3 label=b")
        assertEquals("Added SynapseGroup_1 with 3 synapse(s).", shell.run("connect net1/a net1/b onetoone"))
    }

    @Test
    fun `couple, couplings, and uncouple manage couplings`() {
        val shell = shellWithNetwork()
        shell.run("add network net2")
        shell.run("add neurons 1 in=net2")
        assertEquals("Neuron_1 > Neuron_1", shell.run("couple net1/Neuron_1 net2/Neuron_1"))
        assertEquals("1  Neuron_1 > Neuron_1", shell.run("couplings"))
        assertEquals("Removed 1 coupling(s).", shell.run("uncouple 1"))
        assertEquals("(none)", shell.run("couplings"))
    }

    @Test
    fun `a neuron can be coupled to a time series`() {
        val shell = shellWithNetwork()
        shell.run("add timeseries plot1")
        shell.run("couple net1/Neuron_1 \"plot1/Series 1\"")
        assertEquals(1, shell.workspace.couplingManager.couplings.size)
    }

    @Test
    fun `couple can name attributes`() {
        val shell = shellWithNetwork()
        shell.run("add network net2")
        shell.run("add neurons 1 in=net2")
        shell.run("couple net1/Neuron_1:activation net2/Neuron_1:addInputValue")
        val coupling = shell.workspace.couplingManager.couplings.single()
        assertEquals("getActivation", coupling.producer.method.name)
        assertEquals("addInputValue", coupling.consumer.method.name)
    }

    @Test
    fun `attrs lists attributes and couple reports an unknown one`() {
        val shell = shellWithNetwork()
        assertTrue(shell.run("attrs net1/Neuron_1").contains("activation"))
        assertEquals("Neuron_1 has no attribute nope. See attrs.", shell.run("couple net1/Neuron_1:nope net1/Neuron_2"))
    }

    @Test
    fun `rm removes models and components`() {
        val shell = shellWithNetwork()
        assertEquals("Removed 1 object(s).", shell.run("rm net1/Synapse_1"))
        assertEquals(0, shell.network().getModels<Synapse>().size)
        shell.workspace.markClean()
        shell.run("rm net1")
        assertEquals("(empty)", shell.run("ls"))
    }

    @Test
    fun `rm needs force to remove a component with unsaved changes`() {
        val shell = shellWithNetwork()
        shell.run("add neurons 1 in=net1")
        assertEquals("net1 has unsaved changes. Save it first, or use rm <path> force.", shell.run("rm net1"))
        assertEquals("net1 has unsaved changes. Save it first, or use rm <path> force.", shell.run("rm * where type=NetworkComponent"))
        assertEquals("net1", shell.run("ls"))
        assertEquals("Removed 1 object(s).", shell.run("rm net1 force"))
        assertEquals("(empty)", shell.run("ls"))
    }

    @Test
    fun `rm force works with a condition and does not affect removing models`() {
        val shell = shellWithNetwork()
        assertEquals("Removed 1 object(s).", shell.run("rm net1/* where type=Synapse"))
        assertEquals("Removed 1 object(s).", shell.run("rm * force where type=NetworkComponent"))
        assertEquals("(empty)", shell.run("ls"))
    }

    @Test
    fun `rm completes force after the path`() {
        assertEquals("rm net1 force ", shellWithNetwork().complete("rm net1 fo").line)
    }

    @Test
    fun `randomize and clear change activations`() {
        val shell = shellWithNetwork()
        assertEquals("Cleared 1 object(s).", shell.run("clear net1"))
        assertEquals(0.0, shell.neuron("Neuron_1").activation)
        assertEquals("Randomized 1 model(s).", shell.run("randomize net1/Neuron_1"))
        assertNotEquals(0.0, shell.neuron("Neuron_1").activation)
    }

    @Test
    fun `sims lists simulations and open needs the desktop`() {
        val shell = shellWithNetwork()
        assertTrue(shell.run("sims xor").contains("XOR"))
        assertEquals("Simulations can only be opened from the desktop.", shell.run("open XOR"))
    }

    @Test
    fun `rand runs randomize and help names it`() {
        val shell = shellWithNetwork()
        assertEquals("Randomized 1 model(s).", shell.run("rand net1/Neuron_1"))
        assertTrue(shell.run("help randomize").contains("Short form: rand"))
    }

    @Test
    fun `sim suggests open`() {
        assertEquals("Did you mean: open XOR force", shellWithNetwork().run("sim XOR force"))
    }

    @Test
    fun `layout arranges neurons from their top left corner`() {
        val shell = CommandShell(Workspace())
        shell.run("add network net1")
        shell.run("add neurons 4")
        val neurons = shell.network().getModels<Neuron>().toList()
        neurons.forEachIndexed { i, neuron -> neuron.setLocation(100.0 + 7 * i, 200.0 + 90 * i) }

        assertEquals("Laid out 4 neuron(s).", shell.run("layout net1/Neuron_* line spacing=30"))
        assertEquals(listOf(100.0, 130.0, 160.0, 190.0), neurons.map { it.x })
        assertEquals(listOf(200.0, 200.0, 200.0, 200.0), neurons.map { it.y })

        // With no type a grid is used, and giving the number of columns is enough for it to be used
        shell.run("layout net1/Neuron_* numColumns=3 hSpacing=10 vSpacing=20")
        assertEquals(listOf(100.0, 110.0, 120.0, 100.0), neurons.map { it.x })
        assertEquals(listOf(200.0, 200.0, 200.0, 220.0), neurons.map { it.y })
    }

    @Test
    fun `layout arranges a collection by itself and other neurons together`() {
        val shell = CommandShell(Workspace())
        shell.run("add network net1")
        shell.run("add neurons 2")
        shell.run("add collection numNeurons=2 label=left")
        val collection = shell.network().getModels<NeuronCollection>().single()
        val others = shell.network().getModels<Neuron>().filter { it !in collection.neuronList }
        others.forEach { it.setLocation(0.0, 0.0) }
        collection.neuronList.forEach { it.setLocation(500.0, 500.0) }

        assertEquals("Laid out 4 neuron(s).", shell.run("layout net1/* line spacing=30"))

        assertEquals(listOf(0.0, 30.0), others.map { it.x })
        assertEquals(listOf(500.0, 530.0), collection.neuronList.map { it.x })
        assertEquals("Line", collection.layout.name)
    }

    @Test
    fun `layout reports what it can't use and moves nothing`() {
        val shell = shellWithNetwork()
        val before = shell.network().getModels<Neuron>().map { it.location }
        assertTrue(shell.run("layout net1/Neuron_* line columns=2").startsWith("Line layout has no setting columns."))
        assertEquals("numColumns must be at least 1.", shell.run("layout net1/Neuron_* grid numColumns=0"))
        assertTrue(shell.run("layout net1/Neuron_* circle").startsWith("Unknown value for layout: circle."))
        assertTrue(shell.run("layout net1/Synapse_1").startsWith("Nothing to lay out in net1/Synapse_1."))
        assertEquals(before, shell.network().getModels<Neuron>().map { it.location })
    }

    @Test
    fun `layout leaves the number of columns automatic when the line says to`() {
        val shell = CommandShell(Workspace())
        shell.run("add network net1")
        shell.run("add neurons 4")
        shell.run("layout net1/Neuron_* autoColumns=true numColumns=4")
        assertEquals(2, shell.network().getModels<Neuron>().map { it.x }.distinct().size)
    }

    @Test
    fun `a number of columns given to add is used`() {
        val shell = shellWithNetwork()
        for (layout in listOf("grid", "HexagonalGrid")) {
            shell.run("add hopfield numNeurons=10 layout=$layout layout.numColumns=5")
            val neurons = shell.network().allModels.filterIsInstance<Hopfield>().last().neuronGroup.neuronList
            assertEquals(2, neurons.map { it.y }.distinct().size, layout)
        }
        assertEquals("numColumns must be at least 1.", shell.run("add hopfield layout.numColumns=0"))
        assertEquals(2, shell.network().allModels.filterIsInstance<Hopfield>().size)
    }

    @Test
    fun `add enables a setting that is given and set only says that it is not enabled`() {
        val shell = shellWithNetwork()
        shell.run("add competitive leakyLearningRate=0.1")
        shell.run("add competitive")
        val (enabled, disabled) = shell.network().allModels.filterIsInstance<CompetitiveNetwork>()
        assertTrue(enabled.useLeakyLearning)

        assertEquals(
            "Set leakyLearningRate to 0.2. Note that this will have no effect until useLeakyLearning is set to true.",
            shell.run("set net1/${disabled.id} leakyLearningRate=0.2")
        )
        assertEquals(0.2, disabled.leakyLearningRate)
        assertFalse(disabled.useLeakyLearning)

        assertEquals("", shell.run("set net1/${disabled.id} leakyLearningRate=0.3 useLeakyLearning=true"))
        assertTrue(disabled.useLeakyLearning)
    }

    @Test
    fun `layout completes types, settings, and their values`() {
        val shell = shellWithNetwork()
        assertEquals("layout net1/Neuron_1 Line ", shell.complete("layout net1/Neuron_1 li").line)
        assertEquals("layout net1/Neuron_1 line spacing=", shell.complete("layout net1/Neuron_1 line sp").line)
        assertEquals("layout net1/Neuron_1 line orientation=Vertical ", shell.complete("layout net1/Neuron_1 line orientation=v").line)
    }

    @Test
    fun `remove and delete suggest rm and remove nothing`() {
        val shell = shellWithNetwork()
        assertEquals("Did you mean: rm net1/Neuron_1", shell.run("remove net1/Neuron_1"))
        assertEquals("Did you mean: rm net1/Neuron_1", shell.run("delete net1/Neuron_1"))
        assertEquals("Did you mean: rm <path>", shell.run("remove"))
        assertEquals("Did you mean: rm <path>", shell.run("delete"))
        assertEquals(2, shell.network().getModels<Neuron>().size)
    }

    @Test
    fun `clear workspace suggests removing every component, unless a component has that name`() {
        assertEquals("Did you mean: rm /* force", shellWithNetwork().run("clear workspace"))
        assertEquals("Cleared 1 object(s).", shellWithNetwork("workspace").run("clear workspace"))
    }

    @Test
    fun `examples shows one of each command, or all for one command`() {
        val shell = shellWithNetwork()
        val all = shell.run("examples")
        assertTrue(all.startsWith("Enter examples <command> for more.\n# Add\nadd network demo\ncd demo\n"), all)
        assertTrue(all.contains("connect NeuronArray_1 NeuronArray_2\nadd timeseries plot1\n"), all)
        assertTrue(all.contains("# Inspect\nls\ncd net1\npwd\nshow\n"), all)
        assertTrue(shell.run("tour").endsWith(tour.joinToString("\n\n")))
        assertEquals(plainText(workspaceCommands["set"]!!.examples.compact()), shell.run("examples set"))
    }

    @Test
    fun `the add walkthrough runs in a workspace that has a network`() {
        val shell = shellWithNetwork()
        for (line in addWalkthrough.lines) {
            runBlocking { withTimeout(30_000) { shell.executeOrThrow(line) } }
        }
        assertEquals(1, shell.workspace.getComponent("demo").let { it as NetworkComponent }.network.getModels<WeightMatrix>().size)
    }

    @Test
    fun `the tour runs in order in an empty workspace`() {
        val shell = CommandShell(Workspace())
        runBlocking {
            for (line in tour.flatMap { it.lines }) {
                try {
                    withTimeout(30_000) { shell.executeOrThrow(line) }
                } catch (e: CommandException) {
                    throw AssertionError("$line: ${e.message}")
                }
            }
        }
        shell.workspace.stop()
    }

    @Test
    fun `help marks command names bold for the terminal`() {
        val shell = shellWithNetwork()
        val styled = runBlocking { shell.executeStyled("help") }
        assertTrue(styled.contains("  ${bold("ls")} [path]"), styled)
        assertEquals("ls [path]", plainText(bold("ls") + " [path]"))
    }

    @Test
    fun `cls calls back to clear the screen`() {
        var cleared = false
        val shell = shellWithNetwork().apply { onClearScreen = { cleared = true } }
        shell.run("cls")
        assertTrue(cleared)
    }

    @Test
    fun `set completes property names and then values`() {
        val shell = shellWithNetwork()
        assertEquals("set net1/Neuron_1 activation=", shell.complete("set net1/Neuron_1 activ").line)
        assertEquals("set net1/Neuron_1 updateRule=Sigmoidal ", shell.complete("set net1/Neuron_1 updateRule=Sigmoidal").line)
    }

    @Test
    fun `settings after a dot complete`() {
        val shell = shellWithNetwork()
        assertEquals("set net1/Neuron_1 updateRule.slope=", shell.complete("set net1/Neuron_1 updateRule.sl").line)
        assertEquals("get net1/Neuron_1 updateRule.slope ", shell.complete("get net1/Neuron_1 updateRule.sl").line)
        assertEquals("ls net1 where updateRule.slope", shell.complete("ls net1 where updateRule.sl").line)
        assertEquals("set net1/Neuron_1 updateRule.addNoise=true ", shell.complete("set net1/Neuron_1 updateRule.addNoise=t").line)
        assertEquals("ls net1 where updateRule.addNoise=true ", shell.complete("ls net1 where updateRule.addNoise=t").line)
        assertEquals("get net1/Neuron_1 updateRule where activation", shell.complete("get net1/Neuron_1 updateRule where activ").line)
        assertEquals("ls net1 where updateRule.addNoise = true ", shell.complete("ls net1 where updateRule.addNoise = t").line)
        assertEquals("add hopfield layout=Line layout.orientation=", shell.complete("add hopfield layout=Line layout.ori").line)

        val completion = shell.complete("set net1/Neuron_1 updateRule.")
        assertEquals("set net1/Neuron_1 updateRule.", completion.line)
        assertTrue("updateRule.slope" in completion.options, "${completion.options}")
    }

    @Test
    fun `settings after a dot are those of a type chosen earlier on the line, which is not applied`() {
        val shell = shellWithNetwork()
        val line = "set net1/Neuron_* updateRule=IntegrateAndFire updateRule."
        assertTrue("updateRule.threshold" in shell.complete(line).options, "${shell.complete(line).options}")
        assertFalse("updateRule.slope" in shell.complete(line).options)
        assertEquals("Linear", shell.run("get net1/Neuron_1 updateRule"))
    }

    @Test
    fun `settings of update rules that differ are offered only in a condition or once one type is chosen`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Neuron_2 updateRule=IntegrateAndFire")
        for (line in listOf("set net1/Neuron_* updateRule.", "get net1/Neuron_* updateRule.", "set net1/Neuron_* updateRule.sl")) {
            assertEquals(line, shell.complete(line).line)
            assertEquals(emptyList<String>(), shell.complete(line).options, line)
        }
        assertEquals("set net1/Neuron_* updateRule=Linear updateRule.slope=", shell.complete("set net1/Neuron_* updateRule=Linear updateRule.sl").line)
        assertEquals("ls net1 where updateRule.slope", shell.complete("ls net1 where updateRule.sl").line)
        assertEquals("ls net1 where updateRule.threshold", shell.complete("ls net1 where updateRule.thr").line)
        assertEquals("Neuron_1", shell.run("ls net1 where updateRule.slope=1"))
    }

    @Test
    fun `get completes facts as well as properties`() {
        val shell = shellWithNetwork()
        assertEquals("get net1/Neuron_1 fanOut ", shell.complete("get net1/Neuron_1 fanO").line)
        assertEquals("set net1/Neuron_1 fanO", shell.complete("set net1/Neuron_1 fanO").line)
    }

    @Test
    fun `where completes names from what the path contains`() {
        val shell = shellWithNetwork()
        assertEquals("ls net1 where fanOut", shell.complete("ls net1 where fanO").line)
        val options = shell.complete("ls net1 where ").options
        assertTrue("activation" in options && "strength" in options && "type" in options && "not" in options, "$options")
        assertEquals("set net1/* strength=0 where (fanOut", shell.complete("set net1/* strength=0 where (fanO").line)
    }

    @Test
    fun `where completes values after equals`() {
        val shell = shellWithNetwork()
        assertEquals(listOf("type=Neuron", "type=Synapse"), shell.complete("ls net1 where type=").options.sorted())
        assertEquals("ls net1 where type=Synapse ", shell.complete("ls net1 where type=Syn").line)
        assertEquals("ls net1 where type = Synapse ", shell.complete("ls net1 where type = Syn").line)
        assertEquals("ls net1 where clamped=true ", shell.complete("ls net1 where clamped=t").line)
    }

    @Test
    fun `where completes a value containing spaces so that the condition can be run`() {
        val shell = shellWithNetwork()
        val line = shell.complete("ls net1 where updateRule.clippingType=P").line
        assertEquals("ls net1 where updateRule.clippingType=\"Piecewise linear\" ", line)
        assertEquals("Neuron_1  Neuron_2", shell.run(line))
        assertEquals("Neuron_1  Neuron_2", shell.run(shell.complete("ls net1 where type=Neuron and updateRule.clippingType=P").line))
    }

    @Test
    fun `a condition on a property of the current location completes from that location`() {
        val shell = shellWithNetwork()
        shell.run("cd net1/Neuron_1")
        assertEquals("get updateRule where activation", shell.complete("get updateRule where activ").line)
        assertFalse("slope" in shell.complete("get ../Neuron_* updateRule where ").options)
    }

    @Test
    fun `where completes and or after a comparison`() {
        val shell = shellWithNetwork()
        assertEquals(listOf("and", "or"), shell.complete("ls net1 where activation>0.5 ").options)
        assertEquals("ls net1 where fanIn > 0 and ", shell.complete("ls net1 where fanIn > 0 a").line)
        assertEquals("ls net1 where activation>0.5", shell.complete("ls net1 where activation>0.5").line)
    }

    @Test
    fun `add completes types`() {
        assertEquals("add network ", shellWithNetwork().complete("add netw").line)
    }

    @Test
    fun `grep filters the lines of show`() {
        val output = shellWithNetwork().run("show net1/Neuron_1 | grep activation")
        assertEquals("  activation: 0.75", output)
    }

    @Test
    fun `grep ignores case and accepts several words`() {
        assertEquals("  activation: 0.75", shellWithNetwork().run("show net1/Neuron_1 | grep ACTIVATION: 0"))
    }

    @Test
    fun `ls is one item per line when piped`() {
        assertEquals("Neuron_1\nNeuron_2", shellWithNetwork().run("ls net1 | grep Neuron"))
    }

    @Test
    fun `grep works without spaces around the pipe`() {
        assertEquals("Synapse_1", shellWithNetwork().run("ls net1|grep Syn"))
    }

    @Test
    fun `a pipe inside quotes is an ordinary character`() {
        assertEquals(listOf("set", "x", "label=a|b"), tokenize("set x \"label=a|b\""))
    }

    @Test
    fun `only grep can follow a pipe`() {
        val shell = shellWithNetwork()
        for (line in listOf("ls | more", "ls | grep", "ls | grep a | grep b")) {
            assertEquals("The only pipe is | grep <text>.", shell.run(line), line)
        }
    }

    @Test
    fun `select fires a selection on the model's network`() {
        val shell = shellWithNetwork()
        val selections = CopyOnWriteArrayList<List<NetworkModel>>()
        shell.network().events.selected.on(Dispatchers.Unconfined) { selections.add(it) }
        assertEquals("Selected 2 object(s).", shell.run("select net1/Neuron_*"))
        runBlocking { withTimeout(30_000) { while (selections.isEmpty()) delay(5) } }
        assertEquals(listOf("Neuron_1", "Neuron_2"), selections.single().mapNotNull { it.id }.sorted())
    }

    @Test
    fun `select rejects something that is not a model`() {
        assertEquals("net1 can't be selected.", shellWithNetwork().run("select net1"))
    }

    @Test
    fun `select and at reach models inside a subnetwork`() {
        val workspace = Workspace()
        val component = NetworkComponent("net1")
        val hopfield = Hopfield(3)
        runBlocking { component.network.addNetworkModels(hopfield) }
        workspace.addWorkspaceComponent(component)
        val inner = hopfield.neuronGroup.neuronList.first()
        val shell = CommandShell(workspace, selectedModels = { listOf(inner) })
        val selections = CopyOnWriteArrayList<List<NetworkModel>>()
        component.network.events.selected.on(Dispatchers.Unconfined) { selections.add(it) }

        assertEquals("Selected 3 object(s).", shell.run("select net1/${hopfield.id}/${hopfield.neuronGroup.id}/*"))
        assertEquals("Selected 1 object(s).", shell.run("select @"))
        runBlocking { withTimeout(30_000) { while (selections.size < 2) delay(5) } }
        assertEquals(3, selections[0].size)
        assertEquals(listOf(inner), selections[1])
    }

    @Test
    fun `adding a component with a bad option leaves nothing behind`() {
        val shell = CommandShell(Workspace())
        assertTrue(shell.run("add network net1 foo=1").startsWith("Network has no property foo"))
        assertEquals("(empty)", shell.run("ls"))
        assertEquals("Added net1.", shell.run("add network net1"))
    }

    @Test
    fun `types hidden from dialogs are hidden here too`() {
        val shell = shellWithNetwork()
        val output = shell.run("set net1/Neuron_1 updateRule=Allostatic")
        assertTrue(output.startsWith("Unknown value for updateRule: Allostatic."), output)
        assertFalse(shell.complete("set net1/Neuron_1 updateRule=").options.any { it.contains("Allostatic") })
    }

    private fun shellWithTwoNetworks(): CommandShell {
        val shell = shellWithNetwork()
        val second = NetworkComponent("net2")
        runBlocking { second.network.addNetworkModels(Neuron().apply { activation = 0.25 }) }
        shell.workspace.addWorkspaceComponent(second)
        return shell
    }

    @Test
    fun `a bare name is found wherever it is`() {
        val shell = shellWithNetwork()
        assertEquals("0.75", shell.run("get Neuron_1 activation"))
        shell.run("set Synapse_1 strength=2")
        assertEquals("2", shell.run("get net1/Synapse_1 strength"))
    }

    @Test
    fun `a name in several places is reported with its places`() {
        assertEquals(
            "Neuron_1 is in 2 places: net1/Neuron_1, net2/Neuron_1. Use a longer path.",
            shellWithTwoNetworks().run("get Neuron_1 activation")
        )
    }

    @Test
    fun `the current location is searched before everywhere`() {
        val shell = shellWithTwoNetworks()
        shell.run("cd net2")
        assertEquals("0.25", shell.run("get Neuron_1 activation"))
        assertEquals("0.75", shell.run("get net1/Neuron_1 activation"))
    }

    @Test
    fun `an approximate name is not acted on, and what it may mean is suggested`() {
        val shell = shellWithNetwork()
        assertEquals("Not found: neuron1. Did you mean net1/Neuron_1? Tab completes names.", shell.run("get neuron1 activation"))
        assertEquals("Not found: net1/neuron2. Did you mean net1/Neuron_2? Tab completes names.", shell.run("rm net1/neuron2"))
        assertEquals(2, shell.network().getModels<Neuron>().size)
        assertEquals("0.75", shell.run("get neuron_1 activation"))
    }

    @Test
    fun `completion turns an approximate name into the real one`() {
        val shell = shellWithNetwork()
        assertEquals("rm net1/Neuron_2 ", shell.complete("rm net1/neuron2").line)
        assertEquals("get net1/Neuron_1 ", shell.complete("get neuron1").line)
        shell.run("cd net1")
        assertEquals("get Neuron_1 ", shell.complete("get neuron1").line)
    }

    @Test
    fun `completion finds a name anywhere from part of it`() {
        val shell = shellWithNetwork()
        val completion = shell.complete("show euron")
        assertEquals(listOf("net1/Neuron_1", "net1/Neuron_2"), completion.options)
        assertEquals("show net1/Neuron_", completion.line)
    }

    @Test
    fun `a partial property name is not acted on, and completion supplies the real one`() {
        val shell = shellWithNetwork()
        assertEquals(
            "Neuron has no property act. Did you mean activation? Use show to see its properties.",
            shell.run("set net1/Neuron_1 act=0.3")
        )
        assertEquals(
            "Neuron has no property rule. Did you mean updateRule? Use show to see its properties.",
            shell.run("set net1/Neuron_1 rule=Sigmoidal")
        )
        assertEquals("0.75", shell.run("get net1/Neuron_1 activation"))
        assertEquals("set net1/Neuron_1 updateRule=", shell.complete("set net1/Neuron_1 rule").line)
        assertEquals("get net1/Neuron_1 updateRule ", shell.complete("get net1/Neuron_1 rule").line)
    }

    @Test
    fun `a partial property name in a condition matches nothing, and completion supplies the real one`() {
        val shell = shellWithNetwork()
        assertEquals("Nothing has a property called act. Use show to see property names.", shell.run("ls net1 where act>0.5"))
        assertEquals("ls net1 where activation", shell.complete("ls net1 where activ").line)
        val options = shell.complete("ls net1 where rule").options
        assertTrue("updateRule" in options && "learningRule" in options, options.toString())
        assertEquals("ls net1/Neuron_* where updateRule", shell.complete("ls net1/Neuron_* where rule").line)
    }

    @Test
    fun `a partial option is not acted on, and completion supplies the real one`() {
        val shell = shellWithNetwork()
        assertEquals(
            "Unknown value for strategy: all. Did you mean AllToAll?",
            shell.run("connect net1/Neuron_2 net1/Neuron_1 all")
        )
        assertEquals("Unknown value for updateRule: sig. Did you mean Sigmoidal?", shell.run("set net1/Neuron_1 updateRule=sig"))
        assertEquals(1, shell.network().getModels<Synapse>().size)
        assertEquals("connect net1/Neuron_2 net1/Neuron_1 AllToAll ", shell.complete("connect net1/Neuron_2 net1/Neuron_1 all").line)
        assertEquals("connect net1/Neuron_2 net1/Neuron_1 FixedDegree ", shell.complete("connect net1/Neuron_2 net1/Neuron_1 degree").line)
        assertEquals("Added 1 synapse(s).", shell.run("connect net1/Neuron_2 net1/Neuron_1 alltoall"))
    }

    @Test
    fun `couple completes attribute names and reports a partial one`() {
        val shell = shellWithNetwork()
        assertEquals("couple net1/Neuron_1:activation ", shell.complete("couple net1/Neuron_1:activ").line)
        assertEquals(
            "couple net1/Neuron_1:activation net1/Neuron_2:addInputValue ",
            shell.complete("couple net1/Neuron_1:activation net1/Neuron_2:addinput").line
        )
        val output = shell.run("couple net1/Neuron_1:activ net1/Neuron_2:addInputValue")
        assertTrue(output.startsWith("Neuron_1 has no attribute activ. Did you mean activation"), output)
        assertEquals("(none)", shell.run("couplings"))
    }

    @Test
    fun `a component is found from inside another`() {
        val shell = shellWithTwoNetworks()
        shell.run("cd net1")
        assertEquals("Neuron_1", shell.run("ls net2"))
    }

    @Test
    fun `a neuron in a collection is one object, not two places`() {
        val shell = shellWithNetwork()
        shell.run("add collection numNeurons=2 in=net1 label=group")
        val inCollection = shell.run("ls net1/group").split("  ").first()
        assertEquals("0", shell.run("get $inCollection activation"))
    }

    @Test
    fun `a range stands for each of its values`() {
        val shell = shellWithNetwork()
        shell.run("add neurons 3 in=net1")
        assertEquals("Set 3 objects.", shell.run("set net1/Neuron_{2..4} activation=0.5"))
        assertEquals("Neuron_1: 0.75\nNeuron_2: 0.5\nNeuron_3: 0.5\nNeuron_4: 0.5\nNeuron_5: 0", shell.run("get net1/Neuron_* activation"))
        assertEquals("Neuron_1: 0.75\nNeuron_5: 0", shell.run("get Neuron_{1,5} activation"))
    }

    @Test
    fun `two stars match at any depth`() {
        val shell = shellWithTwoNetworks()
        assertEquals("Neuron_1  Neuron_2  Neuron_1", shell.run("ls **/Neuron_*"))
    }

    @Test
    fun `a pattern that matches nothing suggests looking everywhere`() {
        assertEquals("Not found: Neuron_*. To look everywhere, use **/Neuron_*.", shellWithNetwork().run("ls Neuron_*"))
    }

    @Test
    fun `braces expand like a shell`() {
        assertEquals(listOf("n1", "n2", "n3"), expandBraces("n{1..3}"))
        assertEquals(listOf("n3", "n2"), expandBraces("n{3..2}"))
        assertEquals(listOf("a/x1", "a/x2", "b/x1", "b/x2"), expandBraces("{a,b}/x{1..2}"))
        assertEquals(listOf("plain{x}"), expandBraces("plain{x}"))
        assertTrue(shellWithNetwork().run("ls Neuron_{1..1000000}").contains("too large"))
    }

    @Test
    fun `a long command reports progress`() {
        val shell = shellWithNetwork()
        shell.run("add neurons 1000 in=net1")
        shell.run("set net1/Neuron_* activation=1")
        val progress = shell.progress!!
        assertEquals("Setting", progress.what)
        assertEquals(1002, progress.total)
    }

    @Test
    fun `add makes neuron arrays and connect joins them with a weight matrix`() {
        val shell = shellWithNetwork()
        assertEquals("Added NeuronArray_1.", shell.run("add array numNodes=10 in=net1"))
        shell.run("add array numNodes=5 in=net1")
        assertEquals("Added WeightMatrix_1.", shell.run("connect net1/NeuronArray_1 net1/NeuronArray_2"))
        val matrix = shell.network().getModels<WeightMatrix>().single()
        assertEquals(5, matrix.weights.nrow())
        assertEquals(10, matrix.weights.ncol())
    }

    @Test
    fun `connect joins a collection and an array with a weight matrix`() {
        val shell = shellWithNetwork()
        shell.run("add collection numNeurons=3 label=a")
        shell.run("add array numNodes=5 in=net1")
        assertEquals("Added WeightMatrix_1.", shell.run("connect net1/a net1/NeuronArray_1"))
    }

    @Test
    fun `connect leaves layers that are already connected alone`() {
        val shell = shellWithNetwork()
        repeat(2) { shell.run("add array numNodes=5 in=net1") }
        shell.run("connect net1/NeuronArray_1 net1/NeuronArray_2")
        assertEquals("Added 0 weight matrices.", shell.run("connect net1/NeuronArray_1 net1/NeuronArray_2"))
        assertEquals(1, shell.network().getModels<WeightMatrix>().size)

        shell.run("add collection numNeurons=2 label=a")
        shell.run("add collection numNeurons=3 label=b")
        shell.run("connect net1/a net1/b")
        assertEquals(
            "Added nothing: net1/a and net1/b are already connected by a synapse group.",
            shell.run("connect net1/a net1/b")
        )
    }

    @Test
    fun `a connect that fails on a setting leaves nothing behind, so that it can be tried again`() {
        val shell = shellWithNetwork()
        repeat(2) { shell.run("add array numNodes=5 in=net1") }
        assertTrue(shell.run("connect net1/NeuronArray_1 net1/NeuronArray_2 nope=1").startsWith("WeightMatrix has no property nope"))
        assertEquals("Added WeightMatrix_1.", shell.run("connect net1/NeuronArray_1 net1/NeuronArray_2"))

        shell.run("add collection numNeurons=2 label=a")
        shell.run("add collection numNeurons=3 label=b")
        assertTrue(shell.run("connect net1/a net1/b nope=1").startsWith("Synapse has no property nope"))
        assertEquals("Added SynapseGroup_1 with 6 synapse(s).", shell.run("connect net1/a net1/b"))

        assertTrue(shell.run("connect net1/Neuron_2 net1/Neuron_1 nope=1").startsWith("Synapse has no property nope"))
        assertEquals("Added 1 synapse(s).", shell.run("connect net1/Neuron_2 net1/Neuron_1"))
    }

    @Test
    fun `help groups commands`() {
        val listing = shellWithNetwork().run("help")
        assertTrue(listing.startsWith("Add\n  add"), listing)
        assertTrue("\n  couple" in listing && "\nModify\n  set" in listing, listing)
        listOf("Remove", "Inspect", "Run").forEach { assertTrue("\n$it\n" in listing, it) }
    }

    @Test
    fun `help lists every command`() {
        val shell = shellWithNetwork()
        val listed = shell.run("help").lines().filter { it.startsWith("  ") }.map { it.trim().substringBefore(" ") }
        shell.registry.all.forEach { assertTrue(it.name in listed, it.name) }
    }

    @Test
    fun `help on a command shows examples as single lines`() {
        assertTrue(shellWithNetwork().run("help ls").contains("Examples:\nls\nls net1\nls net1/Neuron_*\n"))
    }

    @Test
    fun `every example line is a known command or a comment`() {
        for (command in workspaceCommands.all) {
            assertTrue(command.examples.isNotEmpty(), command.name)
            for (example in command.examples) {
                val firstWords = example.toString().lines().mapNotNull { tokenize(it).firstOrNull() }
                firstWords.forEach { assertTrue(workspaceCommands[it] != null, "$it in $example") }
                assertTrue(command.name in firstWords, example.toString())
            }
        }
    }

    @Test
    fun `every example runs in a small workspace`() {
        // undo and redo need a network window, and their examples are run with one in CommandUndoTest
        val needsDesktop = setOf("open", "undo", "redo")
        for (command in workspaceCommands.all.filter { it.name !in needsDesktop }) {
            for (example in command.examples) {
                val workspace = Workspace()
                val component = NetworkComponent("net1")
                val first = Neuron().apply { activation = 0.75 }
                val second = Neuron()
                runBlocking { component.network.addNetworkModels(first, second, Synapse(first, second)) }
                workspace.addWorkspaceComponent(component)
                val shell = CommandShell(workspace, selectedModels = { listOf(first) })
                runBlocking {
                    shell.executeOrThrow("couple net1/Neuron_1:activation net1/Neuron_2:addInputValue")
                    for (line in example.lines) {
                        try {
                            withTimeout(30_000) { shell.executeOrThrow(line) }
                        } catch (e: CommandException) {
                            throw AssertionError("$line in \"${example.description}\": ${e.message}")
                        }
                    }
                }
                workspace.stop()
                runBlocking { withTimeout(30_000) { while (workspace.updater.isRunning) delay(5) } }
            }
        }
    }

    @Test
    fun `stop entered right after run stops the workspace`() {
        repeat(40) {
            val shell = shellWithNetwork()
            shell.run("run")
            shell.run("stop")
            // Long enough for a run that had not started when stop arrived to start
            runBlocking { delay(50) }
            assertFalse(shell.workspace.updater.isRunning)
        }
    }

    @Test
    fun `changing what is already there counts as unsaved work`() {
        val edits = listOf(
            "set net1/Neuron_1 activation=1",
            "set net1/Synapse_1 strength=2",
            "randomize net1",
            "clear net1/Neuron_1",
            "uncouple all"
        )
        for (line in edits) {
            val shell = shellWithNetwork()
            shell.run("couple net1/Neuron_1:activation net1/Neuron_2:addInputValue")
            shell.workspace.markClean()
            assertFalse(shell.workspace.hasUnsavedWork(), line)
            shell.run(line)
            assertTrue(shell.workspace.hasUnsavedWork(), line)
        }
    }

    @Test
    fun `help where describes conditions`() {
        val help = shellWithNetwork().run("help where")
        assertTrue(help.startsWith("where <condition>"), help)
        assertTrue("ls net1 where label=\"hidden layer\"" in help, help)
    }

    @Test
    fun `a condition after a command that takes none is reported`() {
        assertEquals("add can't be used with where.", shellWithNetwork().run("add neurons 2 where activation>0"))
    }

    @Test
    fun `the where examples run in a small workspace`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Synapse_1 strength=0.9")
        runBlocking { whereExamples.flatMap { it.lines }.forEach { shell.executeOrThrow(it) } }
    }

    @Test
    fun `a where value containing spaces can be quoted`() {
        val shell = shellWithNetwork()
        shell.run("set net1/Neuron_1 label=\"my neuron\"")
        assertEquals("Neuron_1", shell.run("ls net1 where label=\"my neuron\""))
        assertEquals("Neuron_1", shell.run("ls net1 where label = 'my neuron'"))
        assertEquals("Neuron_1", shell.run("ls net1 where \"label='my neuron'\""))
        assertEquals("Neuron_1", shell.run("ls net1 where label=\"my neuron\" | grep Neuron"))
        assertEquals("Neuron_1", shell.run("ls net1 where label=\"my neuron\" # the labelled one"))
    }

    @Test
    fun `set changes nothing when a value is bad or no object has the property`() {
        val shell = shellWithNetwork()
        assertEquals("bias needs a number: oops", shell.run("set net1/Neuron_* activation=0.2 bias=oops"))
        assertEquals("Neuron_1: 0.75\nNeuron_2: 0", shell.run("get net1/Neuron_* activation"))
        assertTrue(shell.run("set net1/* activation=0.2 nope=1").endsWith("has no property nope. Use show to see its properties."))
        assertEquals("Neuron_1: 0.75\nNeuron_2: 0", shell.run("get net1/Neuron_* activation"))
    }

    @Test
    fun `set skips the objects that lack a property`() {
        val shell = shellWithNetwork()
        assertEquals("Set 2 objects.\nSkipped 1 without activation.", shell.run("set net1/* activation=0.2"))
        assertEquals("Neuron_1: 0.2\nNeuron_2: 0.2", shell.run("get net1/Neuron_* activation"))
        shell.run("set net1/* activation=0.5 strength=0.3")
        assertEquals("Neuron_1: 0.5\nNeuron_2: 0.5", shell.run("get net1/Neuron_* activation"))
        assertEquals("0.3", shell.run("get net1/Synapse_1 strength"))
    }

    @Test
    fun `connect skips what is not a neuron`() {
        val shell = shellWithNetwork()
        assertEquals("Added 3 synapse(s).", shell.run("connect net1/* net1/* AllToAll allowSelfConnection=true"))
    }

    @Test
    fun `select warns about what is not drawn on the canvas and selects the rest`() {
        val workspace = Workspace()
        val component = NetworkComponent("net1")
        workspace.addWorkspaceComponent(component)
        lateinit var panel: NetworkPanel
        SwingUtilities.invokeAndWait { panel = NetworkPanel(component) }
        val shell = CommandShell(workspace, networkPanel = { panel })
        // Enough neurons that the synapse group between them is drawn as one arrow
        val size = sqrt(NetworkPreferences.synapseVisibilityThreshold.toDouble()).toInt() + 1
        shell.run("add collection numNeurons=$size in=net1 label=left")
        shell.run("add collection numNeurons=$size in=net1 label=right")
        shell.run("connect net1/left net1/right")

        val output = shell.run("select net1/** where type=Neuron or type=Synapse")

        assertTrue(
            output.startsWith("Selected ${2 * size} object(s).\nWarning: ${size * size} more matched but are not drawn on the canvas"),
            output
        )
        runBlocking { withTimeout(30_000) { while (panel.selectionManager.selection.size != 2 * size) delay(5) } }
    }

    @Test
    fun `a stray word after a command that takes none is reported`() {
        val shell = shellWithNetwork()
        assertEquals("Usage: couplings", shell.run("couplings now"))
        assertEquals("Usage: cls", shell.run("cls extra"))
        assertEquals("Usage: help [command]", shell.run("help ls cd"))
    }

    @Test
    fun `clear by itself points to cls`() {
        assertEquals("clear needs a path, as in clear net1. To clear the screen, use cls.", shellWithNetwork().run("clear"))
    }

    @Test
    fun `stop still stops when a stray word follows it`() {
        val shell = shellWithNetwork()
        shell.run("run")
        val output = shell.run("stop now please")
        assertTrue(output.startsWith("Stopped. Time: "), output)
        assertTrue(output.endsWith("\nstop takes nothing after it, so now please was ignored."), output)
        runBlocking { withTimeout(30_000) { while (shell.workspace.updater.isRunning) delay(5) } }
    }

    @Test
    fun `a range of ranges that stands for too many names is refused`() {
        assertEquals(
            "{1..99999}{1..99999} stands for too many names.",
            shellWithNetwork().run("ls {1..99999}{1..99999}")
        )
    }
    @Test
    fun `history lists the lines of its history by number, or the last few`() {
        val shell = shellWithNetwork()
        assertEquals("", shell.run("history"))
        shell.history = CommandHistory().apply { (1..12).forEach { add("ls $it") } }
        assertTrue(shell.run("history").startsWith(" 1  ls 1\n 2  ls 2\n"), shell.run("history"))
        assertEquals("11  ls 11\n12  ls 12", shell.run("history 2"))
        assertEquals(" 2  ls 2\n12  ls 12", shell.run("history | grep 2"))
        assertEquals(bold("ls 12"), runBlocking { shell.executeStyled("history 1") }.substringAfter("12  "))
    }

    @Test
    fun `history takes nothing but a count`() {
        val shell = shellWithNetwork()
        listOf("history all", "history 0", "history 1 2").forEach { assertEquals("Usage: history [count]", shell.run(it)) }
    }
}
