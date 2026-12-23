/**
 * The commands available at the Simbrain command line. To add one, add a `command` block to [workspaceCommands].
 *
 * The kinds of network model that `add` can make come from [networkModelTypes], apart from loose neurons. A kind of
 * model is made available by listing it there, not by changing `add`, and its settings are read from its template, so
 * the command line takes what its creation dialog shows.
 *
 * A command that changes what is in a network records how to take the change back on the undo stack of the network's
 * canvas, the same stack the GUI records on, so `undo` here and Undo there work through one history in order. A new
 * command that adds or removes models or sets properties should record through [addModels], [remove], or
 * [recordChanges] as the existing ones do, since a change the stack does not know about leaves the actions around it
 * undoing against a network they no longer describe.
 */
package org.simbrain.console

import kotlinx.coroutines.*
import org.simbrain.custom_sims.simulations
import org.simbrain.network.NetworkComponent
import org.simbrain.network.connections.AllToAll
import org.simbrain.network.connections.ConnectionStrategy
import org.simbrain.network.connections.connectionTypes
import org.simbrain.network.core.*
import org.simbrain.network.gui.deleteWithUndo
import org.simbrain.network.gui.addWithUndo
import org.simbrain.network.gui.makeAndAddWithUndo
import org.simbrain.network.gui.subnetworkProtectedModels
import org.simbrain.network.layouts.GridLayout
import org.simbrain.network.layouts.Layout
import org.simbrain.util.UndoManager
import org.simbrain.util.Utils
import org.simbrain.util.callNoArgConstructor
import org.simbrain.util.propertyeditor.CopyableObject
import org.simbrain.util.propertyeditor.EditableObject
import org.simbrain.util.swingDispatcher
import org.simbrain.workspace.*
import org.simbrain.workspace.couplings.Coupling

private const val MAX_SHOWN = 50
private const val RUN_START_TIMEOUT_MS = 5000L

/** Roughly what one property change holds in an undo history: itself and its values before and after. */
private const val BYTES_PER_PROPERTY_CHANGE = 64L
private const val RELAYED = "This window closes when the workspace is replaced, so this is running in the Terminal tab " +
        "at the bottom of the desktop, which stays open."
private val NEURON_WORDS = setOf("neuron", "neurons")

/** Short names accepted by add for component types. */
private val COMPONENT_TYPE_ALIASES = mapOf("net" to "network")

/** A sequence of examples, each building on the last, shown by `tour`. */
val tour = listOf(
    Example("Make a network of 20 neurons with random activations", "add network demo", "add neurons 20 in=demo activation=rand()"),
    Example("Connect them sparsely, using half of the possible connections, with random strengths", "connect demo/Neuron_* demo/Neuron_* sparse connectionDensity=0.5 strength=randn(0,0.5)"),
    Example("Select the neurons that connect to more than two others", "select demo/* where type=Neuron and fanOut>2"),
    Example("Print how many connections each neuron sends", "get demo/Neuron_* fanOut"),
    Example("Prune the weak synapses", "rm demo/* where type=Synapse and abs(strength)<0.2"),
    Example("Strengthen the synapses that are left by 10%", "set demo/* strength=strength*1.1 where type=Synapse"),
    Example("Make the neurons sigmoidal, each with its own random slope", "set demo/Neuron_* updateRule=Sigmoidal updateRule.slope=rand(1,3)"),
    Example("Clamp the first five neurons on, as inputs", "set demo/Neuron_{1..5} clamped=true activation=1"),
    Example("Plot a neuron's activation, then run", "add timeseries plot1", "couple demo/Neuron_10 \"plot1/Series 1\"", "run 50"),
    Example("List the neurons that ended up active", "ls demo where type=Neuron and activation>0.5")
)

/** Shown first by `examples`, under Add: building a small network by adding things and connecting them. */
val addWalkthrough = Example(
    "Make a network, then add neurons, collections, and arrays, and connect each",
    "add network demo", "cd demo", "add neurons 100", "connect Neuron_* Neuron_* sparse",
    "add collection numNeurons=10 label=left", "add collection numNeurons=10 label=right", "connect left right AllToAll",
    "add array numNodes=10", "add array numNodes=5", "connect NeuronArray_1 NeuronArray_2"
)

/** Examples of `where` conditions, shown by `help where`. */
val whereExamples = listOf(
    Example("List the neurons in net1 whose activation is above 0.5", "ls net1 where type=Neuron and activation>0.5"),
    Example("Print the strength of the strong synapses in net1", "get net1/* strength where type=Synapse and abs(strength)>0.5"),
    Example("List what is labelled hidden layer in net1", "ls net1 where label=\"hidden layer\"")
)

/** Completes the name of a network, for commands that act on one as a whole. Declared before the commands that use it. */
private val networkCompletion: Completer = { prior, partial ->
    if (prior.isEmpty()) wordCandidates(networkComponents.map { it.name }, partial) else emptyList()
}

val workspaceCommands: CommandRegistry = commands {

    conditionCompleter = { args, prior, partial -> conditionCandidates(args, prior, partial) }

    corrections = listOf(
        // in = net1 becomes in=net1
        Correction("""(\s[\w.]+)(?:\s+=\s*|=\s+)(?=\S)""", "$1="),
        // add 10 neurons becomes add neurons 10, for any type
        Correction("""^add\s+(\d+)\s+("[^"]*"|[A-Za-z]\w*)""", "add $2 $1"),
        // add neurons 10 to net1 becomes add neurons 10 in=net1, for any type
        Correction("""^(add(?:\s+(?:"[^"]*"|[^\s"])+)+?)\s+(?:to|into|in)\s+((?:"[^"]*"|[^\s"])+)""", "$1 in=$2"),
        // clear workspace becomes rm /* force, unless a component is named workspace
        Correction("""^clear\s+workspace$""", "rm /* force"),
        // sim XOR becomes open XOR
        Correction("""^sim\b""", "open"),
        // remove or delete alone becomes rm <path>, and remove net1 or delete net1 becomes rm net1
        Correction("""^(?:remove|delete)$""", "rm <path>"),
        Correction("""^(?:remove|delete)(?=\s)""", "rm")
    )

    command(
        name = "ls",
        group = "Inspect",
        examples = listOf(
            Example("List the components in the workspace", "ls"),
            Example("List what is in net1", "ls net1"),
            Example("List the neurons in net1", "ls net1/Neuron_*"),
            Example("List neurons anywhere in the workspace", "ls **/Neuron_*"),
            Example("List the neurons in net1 whose activation is above 0.5", "ls net1 where activation>0.5"),
            Example("List the synapses in net1", "ls net1 where type=Synapse"),
            Example("List the neurons in net1 that nothing connects to", "ls net1 where type=Neuron and fanIn=0"),
            Example("List the neurons in net1 that connect to something", "ls net1 where fanOut>0"),
            Example("List the neurons in net1 that are inactive or receive connections", "ls net1 where type=Neuron and (activation=0 or fanIn>0)"),
            Example("List the neurons in net1 whose activation is far from 0 in either direction", "ls net1 where abs(activation)>0.5"),
            Example("List the synapses that come from Neuron_1", "ls net1 where source=Neuron_1"),
            Example("List the linear neurons in net1", "ls net1 where updateRule=Linear"),
            Example("Clamp a neuron, then list the neurons that are not clamped", "set net1/Neuron_1 clamped=true", "ls net1 where type=Neuron and not clamped=true"),
            Example("List every neuron in the workspace", "ls ** where type=Neuron"),
            Example("List what is in net1, keeping lines that mention Synapse", "ls net1 | grep Synapse")
        ),
        usage = "ls [path] [where condition]",
        description = "List contents, or what matches a pattern.",
        listsItems = true,
        takesWhere = true,
        completer = pathCompletion
    ) { args ->
        val nodes = applyWhere(listedNodes(args))
        if (nodes.isEmpty()) "(empty)" else nodes.joinToString("\n") { quoted(it.label) }
    }

    command(
        name = "cd",
        group = "Inspect",
        examples = listOf(
            Example("Go into net1, so that paths start there", "cd net1"),
            Example("Go into a neuron's update rule, then see and change its settings", "cd net1/Neuron_1/updateRule", "show", "set slope=2"),
            Example("Go up one level", "cd .."),
            Example("Go back to the workspace", "cd")
        ),
        usage = "cd [path]",
        description = "Change the current location, to a component, a model, or an object that a property of a model " +
                "holds, such as updateRule. With no path, return to the workspace.",
        completer = pathCompletion
    ) { args ->
        if (args.size > 1) fail("Expected one path. Put names containing spaces in quotes.")
        val node = resolve(args.firstOrNull() ?: "/")
        if (childrenOf(node.value) == null && node.value !is NetworkModel && node.value !is EditableObject) fail("${node.name} has no contents to enter.")
        changeLocation(node)
        ""
    }

    command(
        name = "pwd",
        group = "Inspect",
        examples = listOf(
            Example("Go into net1, then print where you are", "cd net1", "pwd")
        ),
        description = "Print the current location, as a path from the workspace. The prompt shows it too."
    ) { args ->
        noArguments(args, "pwd")
        quoted("/" + current.path.joinToString("/"))
    }

    command(
        name = "show",
        group = "Inspect",
        takesWhere = true,
        examples = listOf(
            Example("Describe the workspace", "show"),
            Example("Show the properties of a neuron", "show net1/Neuron_1"),
            Example("Show what is selected in the GUI", "show @"),
            Example("Show only the lines about a neuron's update rule", "show net1/Neuron_1 | grep rule")
        ),
        usage = "show [path] [where condition]",
        description = "Show the properties of one or more objects.",
        completer = pathCompletion
    ) { args ->
        val nodes = if (args.isEmpty()) listOf(current) else targets(onePath(args))
        val shown = nodes.take(MAX_SHOWN).joinToString("\n\n") { describe(it) }
        if (nodes.size > MAX_SHOWN) "$shown\n\n... and ${nodes.size - MAX_SHOWN} more" else shown
    }

    command(
        name = "get",
        group = "Inspect",
        takesWhere = true,
        examples = listOf(
            Example("Print a neuron's activation", "get net1/Neuron_1 activation"),
            Example("Go into a neuron, then print its activation", "cd net1/Neuron_1", "get activation"),
            Example("Print the activation of every neuron in net1", "get net1/Neuron_* activation"),
            Example("Print the strength of every synapse in net1", "get net1/* strength where type=Synapse"),
            Example("Print how many connections each neuron in net1 receives", "get net1/Neuron_* fanIn"),
            Example("Print the bias of the neurons in net1 that send connections", "get net1/* bias where type=Neuron and fanOut>0"),
            Example("Print where a synapse starts", "get net1/Synapse_1 source"),
            Example("Print the update rule of each neuron in net1", "get net1/Neuron_* updateRule"),
            Example("Print a setting of a neuron's update rule", "get net1/Neuron_1 updateRule.slope"),
            Example("Print the activations in net1, keeping the line for Neuron_1", "get net1/Neuron_* activation | grep Neuron_1")
        ),
        usage = "get [path] <property> [where condition]",
        description = "Print one property of one or more objects. With no path, of the current location.",
        pathsOf = { it.dropLast(1) },
        completer = { prior, partial ->
            fun properties(path: String) = propertyCandidates(path, partial, " ", ::readableNames)
            if (prior.isEmpty()) pathOrPropertyCandidates(partial) { properties(".") } else properties(prior.first())
        }
    ) { args ->
        val usage = "Usage: get [path] <property>"
        val here = args.size == 1 && current.path.isNotEmpty()
        if (args.size != 2 && !here) fail(usage)
        val nodes = targets(if (here) "." else args.first())
        val property = args.last()
        val values = buildList {
            forEachWithProgress(nodes, "Reading") {
                add(it to (readValue(it, property) ?: fail("${it.label} has no property $property." + if (here) " $usage" else "")))
            }
        }
        values.singleOrNull()?.second?.let(::formatValue)
            ?: values.joinToString("\n") { (node, value) -> "${node.label}: ${formatValue(value)}" }
    }

    command(
        name = "select",
        group = "Inspect",
        takesWhere = true,
        examples = listOf(
            Example("Select the neurons in net1", "select net1/Neuron_*"),
            Example("Make a collection labelled input, then select it by its label", "add collection numNeurons=3 in=net1 label=input", "select net1/input"),
            Example("Select the neurons in net1 whose activation is above 0.5", "select net1/* where activation>0.5"),
            Example("Select the synapses in net1", "select net1/* where type=Synapse"),
            Example("Select the neurons in net1 that connect to something", "select net1/* where type=Neuron and fanOut>0"),
            Example("Add neurons, connect them all to each other, then select the neurons that connect to more than two", "add neurons 3 in=net1", "connect net1/Neuron_* net1/Neuron_* AllToAll", "select net1/* where type=Neuron and fanOut>2"),
            Example("Select every neuron in the workspace that nothing connects to", "select ** where type=Neuron and fanIn=0"),
            Example("Clear the selection", "select none")
        ),
        usage = "select <path or none> [where condition]",
        description = "Select models in the GUI, replacing the current selection. Refer to them afterwards with @.",
        completer = pathCompletion
    ) { args ->
        val word = onePath(args)
        val nodes = if (word == "none") emptyList() else targets(word)
        nodes.firstOrNull { it.value !is NetworkModel }?.let { fail("${it.name} can't be selected.") }
        val byNetwork = nodes.groupBy { networkOf(it) }
        var notDrawn = 0
        networkComponents.forEach { component ->
            val models = byNetwork[component.network].orEmpty().map { it.value as NetworkModel }
            // Only what is drawn can be selected, and asking the canvas to select anything else selects nothing at all
            val panel = panelOf(component)
            val drawn = if (panel == null) models else models.filter { panel.modelNodeMap.peek(it) != null }
            notDrawn += models.size - drawn.size
            component.network.selectModels(drawn)
        }
        when {
            word == "none" -> ""
            notDrawn == 0 -> "Selected ${nodes.size} object(s)."
            else -> "Selected ${nodes.size - notDrawn} object(s).\nWarning: $notDrawn more matched but are not drawn " +
                    "on the canvas, so they were not selected. The synapses of a large synapse group are drawn as one arrow."
        }
    }

    command(
        name = "set",
        group = "Modify",
        examples = listOf(
            Example("Set a neuron's activation", "set net1/Neuron_1 activation=1"),
            Example("Make the neurons in net1 sigmoidal, then change a setting of the new rule", "set net1/Neuron_* updateRule=Sigmoidal updateRule.slope=2"),
            Example("Go into a neuron, then set its activation", "cd net1/Neuron_1", "set activation=1"),
            Example("Clamp what is selected in the GUI", "set @ clamped=true"),
            Example("Give two neurons their own random activations between 0 and 10", "set net1/Neuron_{1..2} activation=rand()*10"),
            Example("Give every synapse in net1 a small random strength", "set net1/* strength=randn(0,0.1) where type=Synapse"),
            Example("Spread the activations in net1 evenly from 0 up toward 1", "set net1/Neuron_* activation=i/n"),
            Example("Double every activation in net1", "set net1/Neuron_* activation=activation*2"),
            Example("Give the neurons in net1 above 0.5 random activations between -1 and 1", "set net1/* activation=rand(-1,1) where type=Neuron and activation>0.5"),
            Example("Set two properties at once", "set net1/Neuron_1 activation=0.5 bias=0.1"),
            Example("Set a property of the network itself, after seeing what it has", "show net1", "set net1 timeStep=0.5"),
            Example("Set the bias of the neurons in net1 whose activation is above 0.2", "set net1/* bias=0.8 where type=Neuron and activation>0.2"),
            Example("Do the same for every network in the workspace", "set ** bias=0.8 where type=Neuron and activation>0.2"),
            Example("Give each neuron in net1 a random bias between -1 and 1", "set net1/Neuron_* bias=rand(-1,1)"),
            Example("Give each neuron in net1 its position as its activation: 0, 1, 2, and so on", "set net1/Neuron_* activation=i"),
            Example("Copy each neuron's activation into its bias", "set net1/Neuron_* bias=activation"),
            Example("Round each activation in net1 to one decimal place", "set net1/Neuron_* activation=round(activation*10)/10"),
            Example("Flip the sign of every synapse in net1", "set net1/* strength=-strength where type=Synapse"),
            Example("Make the negative synapses in net1 zero", "set net1/* strength=max(strength,0) where type=Synapse"),
            Example("Set the bounds of every synapse in net1", "set net1/* upperBound=1 lowerBound=-1 where type=Synapse"),
            Example("Make the neurons in net1 sigmoidal with random slopes", "set net1/Neuron_* updateRule=Sigmoidal updateRule.slope=rand(1,3)"),
            Example("Make the neurons in net1 excitatory", "set net1/Neuron_* polarity=Excitatory"),
            Example("Clamp the neurons in net1 that nothing connects to", "set net1/* clamped=true where type=Neuron and fanIn=0"),
            Example("Add ten neurons, spread their activations, then clamp the top half", "add neurons 10 in=net1", "set net1/Neuron_* activation=i/n", "set net1/Neuron_* clamped=true where activation>=0.5")
        ),
        usage = "set [path] key=value ... [where condition]",
        description = "Set properties, of the current location if no path is given. Selectable types are set by name, and their settings use dots. A number can be " +
                "an expression, worked out for each object: use + - * / ^, rand(), rand(a,b), randn(mean,sd), abs, " +
                "sqrt, exp, log, min, max, round, the object's own properties, i for its position from 0, and n for " +
                "how many there are. Leave out spaces, or put the expression in quotes. Objects that lack a " +
                "property are skipped, so net1/* sets it on just those that have it.",
        takesWhere = true,
        completer = { prior, partial ->
            val entered = Arguments.parse(prior)
            val path = entered.words.firstOrNull() ?: "."
            fun properties() = propertyCandidates(path, partial, "=", ::settableNames, entered.options)
            when {
                "=" in partial -> valueCandidates(path, partial, entered.options)
                prior.isEmpty() -> pathOrPropertyCandidates(partial, ::properties)
                else -> properties()
            }
        }
    ) { args ->
        val parsed = Arguments.parse(args)
        val here = parsed.words.isEmpty() && current.path.isNotEmpty()
        if ((parsed.words.size != 1 && !here) || parsed.options.isEmpty()) fail("Usage: set [path] key=value ...")
        val found = targets(if (here) "." else parsed.words.single())
        // Each property is set on the objects that have it and skipped on the rest, so that a pattern like net1/*
        // can be used without first narrowing it to one type. A property that none of the objects have, or a value
        // that can't be used, is reported before anything is changed. A setting reached through a dot is checked
        // as it is set, since another option on the line may replace what it belongs to, as rule=Sigmoidal does
        // for rule.slope.
        val keysFound = found.map { node -> settableKeys(editableObject(node), parsed.options.keys) }
        parsed.options.forEach { (key, value) ->
            if (keysFound.none { key in it }) checkAssignable(editableObject(found.first()), key, value)
        }
        val nodes = found.filterIndexed { i, _ -> keysFound[i].isNotEmpty() }
        nodes.oneOfEachType().forEach { node ->
            val context = expressionContext(node, 0, nodes.size)
            val keys = settableKeys(editableObject(node), parsed.options.keys)
            val checkedFirst = parsed.options.filterKeys { it in keys && "." !in it }.ifEmpty { parsed.options.filterKeys { it in keys } }
            checkedFirst.forEach { (key, value) -> checkAssignable(editableObject(node), key, value, context) }
        }
        var index = 0
        val histories = undoHistoriesOf(nodes)
        val changes = linkedMapOf<String, MutableList<PropertyChange>>()
        val setSomewhere = mutableSetOf<String>()
        val unused = mutableListOf<Pair<PropertyChange, EditableProperty>>()
        var notKept = emptyList<String>()
        holding(histories.values.toList()) {
            try {
                forEachWithProgress(nodes, "Setting") { node ->
                    val context = expressionContext(node, index++, nodes.size)
                    val made = changes.getOrPut(node.path.firstOrNull().orEmpty()) { mutableListOf() }
                    val obj = editableObject(node)
                    val firstMade = made.size
                    parsed.options.forEach { (key, value) ->
                        if (findProperty(obj, key) != null) {
                            made += assign(obj, key, value, context, ::dependentState)
                            setSomewhere += key
                        }
                    }
                    // Looked at once the whole line is applied, since a later option can be what enables an earlier one
                    made.drop(firstMade).forEach { change -> change.disabledBy()?.let { unused += change to it } }
                }
                parsed.options.filterKeys { it !in setSomewhere }.entries.firstOrNull()?.let { (key, value) ->
                    checkAssignable(editableObject(nodes.first()), key, value)
                }
            } finally {
                markChanged(nodes)
                // What was set before a failure or a cancel is recorded too, so that it can be taken back
                notKept = recordChanges(changes, histories, "Set ${parsed.options.keys.joinToString(", ")}")
            }
        }
        listOfNotNull(
            "Set ${nodes.size} objects.".takeIf { nodes.size > 1 },
            "Skipped ${found.size - nodes.size} without ${parsed.options.keys.joinToString(" or ")}."
                .takeIf { found.size > nodes.size },
            unusedSettings(unused, nodes.size),
            "This is too much to keep for undo in ${notKept.joinToString(", ")}, so it can't be undone there."
                .takeIf { notKept.isNotEmpty() }
        ).joinToString("\n")
    }

    command(
        name = "layout",
        group = "Modify",
        examples = listOf(
            Example("Arrange the neurons in net1 in a grid", "layout net1/Neuron_*"),
            Example("Arrange them in a line, closer together", "layout net1/Neuron_* line spacing=30"),
            Example("Arrange them in a column", "layout net1/Neuron_* line orientation=vertical"),
            Example("Arrange ten neurons in a grid with five columns", "add neurons 10 in=net1", "layout net1/Neuron_* grid numColumns=5"),
            Example("Arrange the neurons of a collection", "add collection numNeurons=9 in=net1 label=input", "layout net1/input HexagonalGrid"),
            Example("Arrange what is selected in the GUI", "layout @ line"),
            Example("Arrange just the active neurons in net1", "layout net1/* line where type=Neuron and activation>0.5")
        ),
        usage = "layout <path> [type] [key=value ...] [where condition]",
        description = "Arrange neurons, or the neurons of collections, keeping their top left corner where it is. " +
                "Each collection is arranged by itself, and other neurons are arranged together. With no type, a " +
                "grid is used. Tab after the type lists its settings. Types: " + layoutTypes().keys.joinToString(", "),
        takesWhere = true,
        pathsOf = { it.take(1) },
        completer = { prior, partial ->
            if (prior.isEmpty()) {
                pathCandidates(partial)
            } else {
                val typeWord = Arguments.parse(prior).words.getOrNull(1)
                val types = if (typeWord == null && "=" !in partial) wordCandidates(layoutTypes().keys, partial) else emptyList()
                val layout = runCatching { layoutFrom(typeWord) }.getOrNull()
                types + layout?.let { settingCandidates(it, emptyList(), prior, partial) }.orEmpty()
            }
        }
    ) { args -> layOut(Arguments.parse(args)) }

    command(
        name = "add",
        group = "Add",
        examples = listOf(
            Example("Add 100 neurons", "add neurons 100"),
            Example("Add 100 neurons and connect them sparsely", "add neurons 100", "connect net1/Neuron_* net1/Neuron_* sparse"),
            Example("Add three neuron arrays of 50 nodes each", "add array 3 numNodes=50"),
            Example("Add three neuron arrays of different sizes and connect them in a chain", "add array numNodes=10",
                "add array numNodes=20", "add array numNodes=5",
                "connect net1/NeuronArray_1 net1/NeuronArray_2", "connect net1/NeuronArray_2 net1/NeuronArray_3"),
            Example("Add two collections and connect them all to all", "add collection numNeurons=10 label=left",
                "add collection numNeurons=10 label=right", "connect net1/left net1/right AllToAll"),
            Example("Add a network named net2", "add network net2"),
            Example("Add ten sigmoidal neurons to net1", "add neurons 10 in=net1 updateRule=Sigmoidal"),
            Example("Go into net1, then add neurons to it", "cd net1", "add neurons 10"),
            Example("Add five neurons with random activations", "add neurons 5 in=net1 activation=rand()"),
            Example("Add a collection of five neurons in a line, labelled input", "add collection numNeurons=5 in=net1 label=input layout=line"),
            Example("Add a Hopfield network of 16 neurons laid out in a line", "add hopfield numNeurons=16 layout=line"),
            Example("Add two Hopfield networks", "add hopfield 2"),
            Example("Add a tensor layer with three channels, labelled image", "add tensor height=8 width=8 channels=3 label=image"),
            Example("Add a simple recurrent network to net1", "add srn in=net1 nin=4 nhidden=6 nout=2"),
            Example("Add a backprop network by the size of each layer, from input to output", "add backprop layers=4,6,2"),
            Example("Add a feed forward network, choosing the type of some layers", "add feedforward layers=4,8:linear,8,2:linear"),
            Example("Build the layers of a convolutional network one at a time, each from the one before",
                "add tensor height=8 width=8 label=image", "add conv from=net1/image numFilters=4 label=features",
                "add pool from=net1/features label=pooled", "add flatten from=net1/pooled label=flat",
                "add array from=net1/flat numNodes=3"),
            Example("Add a whole convolutional network from a preset, for 28 by 28 images and 10 classes",
                "add cnn preset=lenet height=28 width=28 outputs=10"),
            Example("Add a time series plot named plot2", "add timeseries plot2"),
            Example("Build a small network from scratch and give it random activations", "add network demo", "add neurons 10 in=demo", "set demo/Neuron_* activation=rand()")
        ),
        usage = "add <type> [count or name] [in=path] [from=path] [key=value ...]",
        description = "Add neurons, another kind of network model, or a component. A number after the type is how " +
                "many to add. A model takes the settings of its creation dialog by name, and Tab after the type lists " +
                "them; in a setting, i is the position of the model from 0 among those added. Loose neurons take " +
                "layout= as well. A conv, pool or flatten layer starts from a model that is already there, given as " +
                "from=, and is connected to it; so does an array given from=. A word after the type of a component " +
                "is its name. net is short for network.",
        completer = { prior, partial ->
            val typeWord = prior.firstOrNull()?.let { typeNamed(it) }
            val templateType = typeWord?.let(::templateType)
            val attachedTypes = typeWord?.let(::attachedTypes).orEmpty()
            // in= and from= are not used together, and a kind that only starts from another never takes in=
            val takesIn = fromPath(prior) == null && (attachedTypes.isEmpty() || templateType != null)
            // What starts from another model is added one at a time, so from= is not used with a count either
            val takesFrom = attachedTypes.isNotEmpty() && prior.none { it.startsWith("in=", ignoreCase = true) } &&
                    Arguments.parse(prior.drop(1)).words.isEmpty()
            when {
                prior.isEmpty() -> wordCandidates(addableTypes(), partial)
                partial.startsWith("in=", ignoreCase = true) ->
                    if (!takesIn) emptyList()
                    else wordCandidates(networkComponents.map { it.name }, partial.substringAfter("=")).map { Candidate("in=${it.text}") }
                partial.startsWith("from=", ignoreCase = true) ->
                    if (!takesFrom) emptyList() else sourceCandidates(attachedTypes, partial)
                attachedTypes.isNotEmpty() && (templateType == null || fromPath(prior) != null) ->
                    attachedSettingCandidates(attachedTypes, prior, partial)
                templateType != null ->
                    settingCandidates(templateType.newTemplate(), MODEL_OPTIONS + listOfNotNull("from".takeIf { takesFrom }), prior, partial)
                else -> emptyList()
            }
        }
    ) { args ->
        val parsed = Arguments.parse(args)
        val type = typeNamed(
            parsed.words.firstOrNull() ?: fail("Usage: add <type> [count or name]. Types: ${addableTypes().joinToString(", ")}")
        )
        val attachedTypes = attachedTypes(type)
        when {
            fromKey(parsed.options) != null -> addFromSource(type, attachedTypes, parsed)
            normalized(type) in NEURON_WORDS -> addNeurons(parsed)
            else -> templateType(type)?.let { addFromTemplate(it, parsed) }
                ?: attachedTypes.firstOrNull()?.let {
                    fail("${it.typeName} starts from ${it.sourceLabel}: add ${it.typeName} from=<path>")
                }
                ?: addComponent(type, parsed)
        }
    }

    command(
        name = "connect",
        group = "Add",
        takesWhere = true,
        examples = listOf(
            Example("Connect two neurons with a strength of 0.5", "connect net1/Neuron_1 net1/Neuron_2 strength=0.5"),
            Example("Connect the neurons in net1 to each other sparsely, with random strengths", "connect net1/Neuron_* net1/Neuron_* sparse strength=randn(0,0.5)"),
            Example("Connect the neurons in net1 sparsely, with 30% of the possible connections", "connect net1/Neuron_* net1/Neuron_* sparse connectionDensity=0.3"),
            Example("Connect each neuron in net1 to one other neuron", "connect net1/Neuron_* net1/Neuron_* FixedDegree degree=1"),
            Example("Connect every neuron in net1 to every one, including itself", "connect net1/Neuron_* net1/Neuron_* AllToAll allowSelfConnection=true"),
            Example("Make two collections and join them with a synapse group", "add collection numNeurons=3 in=net1 label=left", "add collection numNeurons=3 in=net1 label=right", "connect net1/left net1/right"),
            Example("Add two neuron arrays and join them with a weight matrix", "add array numNodes=10 in=net1", "add array numNodes=5 in=net1",
                "connect net1/NeuronArray_1 net1/NeuronArray_2"),
            Example("Make two collections and join them sparsely", "add collection numNeurons=5 in=net1 label=left", "add collection numNeurons=5 in=net1 label=right", "connect net1/left net1/right sparse connectionDensity=0.5")
        ),
        usage = "connect <source> <target> [strategy] [key=value ...]",
        description = "Connect neurons or collections, or join neuron arrays with weight matrices. Strategies: " +
                typeOptions<ConnectionStrategy>(connectionTypes).keys.joinToString(", "),
        completer = { prior, partial ->
            if (prior.size < 2) pathCandidates(partial)
            else wordCandidates(typeOptions<ConnectionStrategy>(connectionTypes).keys, partial)
        }
    ) { args -> connect(Arguments.parse(args)) }

    command(
        name = "couple",
        group = "Add",
        takesWhere = true,
        examples = listOf(
            Example("Make a plot and send a neuron's activation to it", "add timeseries plot1", "couple net1/Neuron_1 \"plot1/Series 1\""),
            Example("Send one neuron's activation to another neuron's input", "couple net1/Neuron_1:activation net1/Neuron_2:addInputValue")
        ),
        usage = "couple <producer[:attribute]> <consumer[:attribute]>",
        description = "Couple objects so that values flow between them each iteration. See attrs for attribute names.",
        completer = { prior, partial ->
            if (":" in partial) attributeCandidates(partial, producing = prior.isEmpty()) else pathCandidates(partial)
        }
    ) { args ->
        if (args.size != 2) fail("Usage: couple <producer[:attribute]> <consumer[:attribute]>")
        couple(args[0], args[1])
    }

    command(
        name = "couplings",
        group = "Inspect",
        examples = listOf(
            Example("List the couplings, numbered for uncouple", "couplings")
        ),
        description = "List the couplings in the workspace."
    ) { args ->
        noArguments(args, "couplings")
        workspace.couplingManager.couplings
            .mapIndexed { index, coupling -> "${index + 1}  ${coupling.id}" }
            .joinToString("\n")
            .ifEmpty { "(none)" }
    }

    command(
        name = "attrs",
        group = "Inspect",
        examples = listOf(
            Example("See what a neuron can send to and receive from other components", "attrs net1/Neuron_1")
        ),
        usage = "attrs <path>",
        description = "List what an object can produce and consume, for couple.",
        completer = pathCompletion
    ) { args ->
        val node = resolve(onePath(args))
        val container = attributeContainer(node)
        with(workspace.couplingManager) {
            "Produces: ${container.producers.joinToString(", ") { attributeName(it) }}\n" +
                    "Consumes: ${container.consumers.joinToString(", ") { attributeName(it) }}"
        }
    }

    command(
        name = "rm",
        group = "Remove",
        takesWhere = true,
        examples = listOf(
            Example("Remove a synapse", "rm net1/Synapse_1"),
            Example("Remove every synapse in net1", "rm net1/* where type=Synapse"),
            Example("Add five neurons, then remove the neurons in net1 with no connections", "add neurons 5 in=net1", "rm net1/* where type=Neuron and fanIn=0 and fanOut=0"),
            Example("Weaken a synapse, then remove the weak synapses in net1", "set net1/Synapse_1 strength=0.01", "rm net1/* where type=Synapse and abs(strength)<0.1"),
            Example("Remove a whole component", "rm net1"),
            Example("Change a component, then remove it without saving the change", "add neurons 2 in=net1", "rm net1 force")
        ),
        usage = "rm <path> [force] [where condition]",
        description = "Remove models or components. Removing models can be undone, removing a component cannot. A " +
                "component with unsaved changes is only removed with force.",
        completer = { prior, partial -> if (prior.isEmpty()) pathCandidates(partial) else wordCandidates(listOf("force"), partial) }
    ) { args ->
        val force = args.size > 1 && args.last() == "force"
        remove(targets(onePath(if (force) args.dropLast(1) else args)), force)
    }

    command(
        name = "uncouple",
        group = "Remove",
        examples = listOf(
            Example("Remove the first coupling listed by couplings", "uncouple 1"),
            Example("Remove every coupling", "uncouple all")
        ),
        usage = "uncouple <number or all>",
        description = "Remove a coupling, using its number from couplings."
    ) { args ->
        val manager = workspace.couplingManager
        val word = args.singleOrNull() ?: fail("Usage: uncouple <number or all>")
        val toRemove: List<Coupling> = if (word == "all") {
            manager.couplings
        } else {
            listOf(word.toIntOrNull()?.let { manager.couplings.getOrNull(it - 1) } ?: fail("No coupling numbered $word."))
        }
        manager.removeCouplings(toRemove)
        if (toRemove.isNotEmpty()) workspace.markChanged()
        "Removed ${toRemove.size} coupling(s)."
    }

    command(
        name = "undo",
        group = "Modify",
        examples = listOf(
            Example("Add neurons, then take that back", "add neurons 5 in=net1", "undo"),
            Example("Undo the last change to net1 from anywhere", "undo net1")
        ),
        usage = "undo [network]",
        description = "Take back the last change to a network. The history is the one the network's window keeps, " +
                "so this also takes back what was done there, and Undo there takes back commands. add, connect, rm, " +
                "and set can be undone where they act on what is in a network. randomize, clear, run, and changes " +
                "to components and couplings cannot.",
        completer = networkCompletion
    ) { args ->
        val (name, history) = undoHistory(args, "undo")
        val undone = toTheEnd("undo") { history.undo() } ?: fail("Nothing to undo in $name.")
        "Undid: ${undone.description}"
    }

    command(
        name = "redo",
        group = "Modify",
        examples = listOf(
            Example("Add neurons, take that back, then bring them back", "add neurons 5 in=net1", "undo", "redo"),
            Example("Redo the last change undone in net1 from anywhere", "redo net1")
        ),
        usage = "redo [network]",
        description = "Make again the last change that undo took back. A new change discards what could be redone.",
        completer = networkCompletion
    ) { args ->
        val (name, history) = undoHistory(args, "redo")
        val redone = toTheEnd("redo") { history.redo() } ?: fail("Nothing to redo in $name.")
        "Redid: ${redone.description}"
    }

    command(
        name = "randomize",
        aliases = listOf("rand"),
        group = "Modify",
        takesWhere = true,
        examples = listOf(
            Example("Randomize everything in net1", "randomize net1"),
            Example("Randomize one neuron", "randomize net1/Neuron_1"),
            Example("Randomize what is selected in the GUI", "randomize @"),
            Example("Randomize the neurons in net1 whose activation is above 0.5", "randomize net1/* where type=Neuron and activation>0.5"),
            Example("Randomize every neuron in the workspace that nothing connects to", "randomize ** where type=Neuron and fanIn=0"),
            Example("Randomize just the synapses in net1", "randomize net1/* where type=Synapse")
        ),
        usage = "randomize <path> [where condition]",
        description = "Randomize models, or everything in a network.",
        completer = pathCompletion
    ) { args ->
        val nodes = targets(onePath(args))
        val models = modelsIn(nodes)
        try {
            forEachWithProgress(models, "Randomizing") { it.randomize() }
        } finally {
            markChanged(nodes)
        }
        "Randomized ${models.size} model(s)."
    }

    command(
        name = "clear",
        group = "Modify",
        takesWhere = true,
        examples = listOf(
            Example("Clear the activations in net1", "clear net1"),
            Example("Clear a neuron, wherever it is", "clear Neuron_1"),
            Example("Clear what is selected in the GUI", "clear @"),
            Example("Clear the neurons in net1 whose activation is above 0.5", "clear net1/* where type=Neuron and activation>0.5")
        ),
        usage = "clear <path> [where condition]",
        description = "Clear activations: set activations and inputs to 0 in a network or in the given neurons and " +
                "other models. Synapse strengths are kept.",
        completer = pathCompletion
    ) { args ->
        if (args.isEmpty()) fail("clear needs a path, as in clear net1. To clear the screen, use cls.")
        val nodes = targets(onePath(args))
        nodes.firstOrNull { it.value !is NetworkComponent && it.value !is NetworkModel }?.let { fail("${it.name} can't be cleared.") }
        try {
            forEachWithProgress(nodes, "Clearing") { node ->
                when (val value = node.value) {
                    is NetworkComponent -> value.network.clearActivations()
                    is NetworkModel -> value.clear()
                }
            }
        } finally {
            markChanged(nodes)
        }
        "Cleared ${nodes.size} object(s)."
    }

    command(
        name = "run",
        group = "Run",
        examples = listOf(
            Example("Run for 100 iterations", "run 100"),
            Example("Run until stopped. Enter stop to halt", "run")
        ),
        usage = "run [iterations]",
        description = "Run the workspace for a number of iterations, or until stop if none is given."
    ) { args ->
        if (args.size > 1) fail("Usage: run [iterations]")
        if (workspace.updater.isRunning) fail("Already running. Enter stop first.")
        if (args.isEmpty()) {
            workspace.run()
            // Running starts in the background, and a stop that arrives before it has started is lost
            withTimeoutOrNull(RUN_START_TIMEOUT_MS) { while (!workspace.updater.isRunning) delay(1) }
            "Running. Enter stop to halt."
        } else {
            val iterations = args.single().toIntOrNull()?.takeIf { it > 0 }
                ?: fail("Iterations must be a positive whole number: ${args.single()}")
            var remaining = iterations
            val context = currentCoroutineContext()
            workspace.iterateWhile {
                progress = Progress("Running", iterations - remaining + 1, iterations)
                --remaining > 0 && workspace.updater.isRunning && context.isActive
            }
            "Ran ${iterations - remaining} of $iterations iterations. Time: ${workspace.time}"
        }
    }

    command(
        name = "stop",
        group = "Run",
        examples = listOf(
            Example("Stop running", "stop")
        ),
        description = "Stop the workspace after the current iteration. Runs at once, even while another command is running.",
        immediate = true
    ) { args ->
        // Stopping is not held up by a stray word after it
        workspace.stop()
        "Stopped. Time: ${workspace.time}" +
                if (args.isEmpty()) "" else "\nstop takes nothing after it, so ${args.joinToString(" ")} was ignored."
    }

    command(
        name = "sims",
        group = "Run",
        examples = listOf(
            Example("List every simulation", "sims"),
            Example("List the simulations whose names mention xor", "sims xor")
        ),
        usage = "sims [text]",
        description = "List simulations, optionally those whose names contain some text."
    ) { args ->
        val text = args.joinToString(" ")
        simulations.items.map { it.first }.filter { it.contains(text, ignoreCase = true) }.toList()
            .joinToString("\n").ifEmpty { "(none)" }
    }

    command(
        name = "open",
        group = "Run",
        examples = listOf(
            Example("Open the XOR simulation, discarding unsaved changes", "open XOR force"),
            Example("Open the XOR simulation and look at its layers", "open XOR force", "ls XOR where type=NeuronCollection", "get XOR/** activation where type=Neuron")
        ),
        usage = "open <simulation> [force]",
        description = "Open a simulation, replacing the current workspace. force discards unsaved changes. From a " +
                "Console window, which closes with the workspace, it runs in the Terminal tab at the bottom of the desktop.",
        completer = { _, partial -> wordCandidates(simulations.items.map { it.first }.toList(), partial) }
    ) { args ->
        val theDesktop = desktop ?: fail("Simulations can only be opened from the desktop.")
        val force = args.size > 1 && args.last() == "force"
        val nameArgs = if (force) args.dropLast(1) else args
        if (nameArgs.isEmpty()) fail("Usage: open <simulation> [force]")
        val sim = chooseOption(simulations.items.toMap(), nameArgs.joinToString(" "), "simulation")
        relayToTerminal?.let { relay ->
            relay("open " + args.joinToString(" ") { quoted(it) })
            return@command RELAYED
        }
        requireSafeToReplace(force, "open <simulation> force")
        withContext(Dispatchers.Default) { sim.run(theDesktop) }
        ""
    }

    command(
        name = "examples",
        group = "Other",
        examples = listOf(
            Example("Show an example of each command", "examples"),
            Example("Show every example for set", "examples set")
        ),
        usage = "examples [command]",
        description = "Show example lines to copy and paste back in.",
        completer = commandCompletion
    ) { args ->
        when (args.size) {
            0 -> {
                // Under Add, the walkthrough stands in for the commands it uses
                val walkedThrough = addWalkthrough.lines.map { it.substringBefore(" ") }
                "Enter examples <command> for more.\n" +
                        inHelpOrder(registry).groupBy { it.group }.entries.joinToString("\n") { (group, members) ->
                            val shown = if (group == "Add") {
                                listOf(addWalkthrough) + members.filter { it.name !in walkedThrough }.mapNotNull { it.examples.firstOrNull() }
                            } else {
                                members.mapNotNull { it.examples.firstOrNull() }
                            }
                            "# $group\n" + shown.compact()
                        }
            }
            1 -> {
                val command = registry[args.single()] ?: fail("Unknown command: ${args.single()}")
                command.examples.compact()
            }
            else -> fail("Usage: examples [command]")
        }
    }

    command(
        name = "tour",
        group = "Other",
        examples = listOf(
            Example("Show the tour", "tour")
        ),
        description = "Show examples that build a small network step by step, to paste in order."
    ) { args ->
        if (args.isNotEmpty()) fail("Usage: tour")
        "Paste these in order. Each builds on the last.\n\n" + tour.joinToString("\n\n") { it.styled() }
    }

    command(
        name = "history",
        group = "Other",
        examples = listOf(
            Example("List the lines entered, with their numbers", "history"),
            Example("List the last 20", "history 20"),
            Example("List the lines that contain add", "history | grep add")
        ),
        usage = "history [count]",
        description = "List the lines entered, numbered, or only the last few. A line that starts with ! runs one of " +
                "them again: !! the last, !5 line 5, !-2 the one before the last, !add the last that starts with add. " +
                "What follows is added to that line, as in !! | grep net1. Tab shows the line without running it."
    ) { args ->
        if (args.size > 1) fail("Usage: history [count]")
        val count = args.firstOrNull()?.let { it.toIntOrNull()?.takeIf { count -> count > 0 } ?: fail("Usage: history [count]") }
        val lines = withContext(swingDispatcher) { history.toList() }
        val width = lines.size.toString().length
        lines.withIndex().toList().takeLast(count ?: lines.size).joinToString("\n") { (index, line) ->
            "${(index + 1).toString().padStart(width)}  ${bold(line)}"
        }
    }

    command(
        name = "cls",
        group = "Other",
        examples = listOf(
            Example("Clear the screen", "cls")
        ),
        description = "Clear the screen."
    ) { args ->
        noArguments(args, "cls")
        onClearScreen()
        ""
    }

    command(
        name = "help",
        group = "Other",
        examples = listOf(
            Example("List the commands", "help"),
            Example("Describe ls, with examples", "help ls"),
            Example("Describe where conditions, with examples", "help where")
        ),
        usage = "help [command]",
        description = "List commands, or describe one. help where describes conditions.",
        completer = { _, partial -> wordCandidates(registry.all.map { it.name } + "where", partial) }
    ) { args ->
        if (args.size > 1) fail("Usage: help [command]")
        if (args.isEmpty()) {
            // helpNotes covers the commands in Other
            inHelpOrder(registry).filter { it.group != "Other" }.groupBy { it.group }.entries.joinToString("\n") { (group, members) ->
                group + "\n" + members.joinToString("\n") { "  " + styledUsage(it) }
            } + "\n\n" + helpNotes()
        } else if (args.first() == "where") {
            whereHelp(registry)
        } else {
            val command = registry[args.first()] ?: fail("Unknown command: ${args.first()}")
            val examples = command.examples.compact()
            val aliases = if (command.aliases.isEmpty()) "" else "\nShort form: ${command.aliases.joinToString(", ")}"
            "${styledUsage(command)}\n${command.description}$aliases" + if (examples.isEmpty()) "" else "\n\nExamples:\n$examples"
        }
    }
}

/** The words of a command line, separated from its `key=value` options. */
private class Arguments(val words: List<String>, val options: Map<String, String>) {
    companion object {
        fun parse(args: List<String>): Arguments {
            val (options, words) = args.partition { "=" in it }
            return Arguments(words, options.associate { it.substringBefore("=") to it.substringAfter("=") })
        }
    }
}

/** What `help` says below the list of commands: a heading for each topic, then a line for each point. */
private fun helpNotes(): String {
    val topics = listOf(
        "Command lines" to listOf(
            "add neurons 10 in=net1" to "a command, its target, then key=value options",
            "<x>" to "required",
            "[x]" to "optional",
            "rand()*10" to "numbers can be expressions (see help set)",
            "| grep <text>" to "filter the output"
        ),
        "Paths" to listOf(
            "net1/Neuron_1" to "an object in net1",
            ".." to "up a level",
            "/" to "the workspace",
            "* ?" to "match any text, or one character",
            "**" to "match at any depth",
            "{1..5}" to "a range",
            "@" to "what is selected in the GUI"
        ),
        "Keys" to listOf(
            "Tab" to "complete",
            "Up arrow" to "recall earlier lines",
            "Ctrl+R" to "search earlier lines",
            "Ctrl+C or Esc" to "cancel"
        ),
        "Screen" to listOf(
            "cls" to "clear the screen",
            (if (Utils.isMacOSX()) "Cmd+F" else "Ctrl+F") to "find text shown here"
        ),
        "History" to listOf(
            "history [count]" to "list earlier lines, numbered",
            "!!" to "run the last line again",
            "!5" to "run line 5 again",
            "!add" to "run the last line starting with add"
        ),
        "More help" to listOf(
            "help <command>" to "details of a command",
            "help where" to "conditions",
            "examples [command]" to "example lines to paste in",
            "tour" to "build a small network step by step"
        )
    )
    val width = topics.maxOf { (_, points) -> points.maxOf { it.first.length } } + 2
    return topics.joinToString("\n\n") { (heading, points) ->
        heading + "\n" + points.joinToString("\n") { (term, meaning) ->
            "  " + bold(term) + " ".repeat(width - term.length) + meaning
        }
    }
}

private fun whereHelp(registry: CommandRegistry): String =
    "${bold("where")} <condition>\n" +
            "End a line with where and a condition to act only on the objects that meet it. Compare a property, type, " +
            "or a fact that show lists, such as fanIn, using = != < > <= >=. Combine comparisons with and, or, not, " +
            "and parentheses, and use the arithmetic and functions that set does. Put a value that contains spaces " +
            "in quotes. An object that lacks the property does not match.\n\n" +
            "Commands that take where: ${registry.all.filter { it.takesWhere }.joinToString(", ") { it.name }}\n\n" +
            "Examples:\n" + whereExamples.compact()

/** Help groups in the order a model is usually built: add things, change them, remove them, then look and run. */
private val GROUP_ORDER = listOf("Add", "Modify", "Remove", "Inspect", "Run", "Other")

private fun inHelpOrder(registry: CommandRegistry) = registry.all.sortedBy { GROUP_ORDER.indexOf(it.group) }

/** A command's usage with its name in bold. */
private fun styledUsage(command: Command) = bold(command.name) + command.usage.removePrefix(command.name)

private fun noArguments(args: List<String>, usage: String) {
    if (args.isNotEmpty()) fail("Usage: $usage")
}

private fun onePath(args: List<String>): String =
    args.singleOrNull() ?: fail("Expected one path. Put names containing spaces in quotes.")

private suspend fun CommandShell.listedNodes(args: List<String>): List<Node> {
    val path = when (args.size) {
        0 -> null
        1 -> args.single()
        else -> fail("Expected one path. Put names containing spaces in quotes.")
    }
    if (path == "@") return selection()
    val found = if (path == null) listOf(current) else resolveAll(path).ifEmpty { fail(notFound(path)) }
    if (found.size > 1 || path?.let { '*' in it || '?' in it || '{' in it } == true) return found
    val node = found.single()
    val children = childrenOf(node.value) ?: membersOf(node.value).ifEmpty { null } ?: fail("${node.name} has no contents. Use show to see its properties.")
    return children.map { (name, value) -> Node(node.path + name, value) }
}

private fun editableObject(node: Node): Any = propertyOwner(node.value)

/**
 * Record that a command edited [nodes], so that closing their components or replacing the workspace offers to save.
 * Adding and removing models is recorded by the network itself; changes to what is already there are not.
 */
private fun CommandShell.markChanged(nodes: List<Node>) {
    nodes.mapNotNull { it.path.firstOrNull() }.distinct().forEach { workspace.getComponent(it)?.markChanged() }
}

/** The undo histories of the networks that [nodes] are in, by the name of their component, in name order. */
private suspend fun CommandShell.undoHistoriesOf(nodes: List<Node>): Map<String, UndoManager> =
    nodes.mapNotNull { it.path.firstOrNull() }.distinct().sorted().mapNotNull { name ->
        (workspace.getComponent(name) as? NetworkComponent)?.let { panelOf(it) }?.let { name to it.undoManager }
    }.toMap(linkedMapOf())

/**
 * Run [block] with nothing being undone or redone in [histories] meanwhile, as a change that takes a while and is
 * recorded at its end needs. They are taken in the order given, which is by component name wherever there are
 * several, so that two shells never wait on each other.
 */
private suspend fun <T> holding(histories: List<UndoManager>, block: suspend () -> T): T =
    if (histories.isEmpty()) block() else histories.first().exclusive { holding(histories.drop(1), block) }

/**
 * Put property changes on the undo stacks of the networks they were made in, as one action for each network. Changes
 * to anything that keeps no undo history are left out.
 *
 * @param changes what was set, in order, by the name of the component it is in
 * @param histories the undo history of each network, by the name of its component
 * @return the networks whose changes are more than their history can hold, and so were not recorded
 */
private fun recordChanges(
    changes: Map<String, List<PropertyChange>>,
    histories: Map<String, UndoManager>,
    description: String
): List<String> {
    val notKept = mutableListOf<String>()
    for ((componentName, made) in changes) {
        val history = histories[componentName] ?: continue
        if (made.isEmpty()) continue
        val action = object : UndoManager.UndoableAction {
            override val description = description
            override val sizeBytes = made.size * BYTES_PER_PROPERTY_CHANGE
            override suspend fun undo() = made.asReversed().forEach { it.undo() }
            override suspend fun redo() = made.forEach { it.redo() }
        }
        // Checked here because a history given an action over its limit forgets everything else to make room
        if (action.sizeBytes > history.maxBytes) notKept += componentName else history.addUndoableAction(action)
    }
    return notKept
}

/**
 * What setting a property changes besides the property itself, as something that puts it back, so that undoing the
 * set restores it too: a neuron's polarity rewrites the strengths of its outgoing synapses, and a new update rule or
 * spike responder starts with new state variables. A property whose setter changes anything else that undo should
 * bring back belongs here.
 */
private fun dependentState(owner: Any, property: String): (() -> Unit)? = when {
    owner is Neuron && property == "polarity" -> {
        val strengths = owner.fanOutUnsafe.values.filterNotNull().map { it to it.strength }
        ({ strengths.forEach { (synapse, strength) -> synapse.strength = strength } })
    }
    owner is Neuron && property == "updateRule" -> owner.dataHolder.let { state -> { owner.dataHolder = state } }
    owner is Synapse && property == "spikeResponder" -> owner.spikeResponderData.let { data -> { owner.spikeResponderData = data } }
    else -> null
}

/**
 * The undo history that `undo` or `redo` acts on, with the name of its network: that of the network given, or the one
 * the current location is in, or the only one there is.
 */
private suspend fun CommandShell.undoHistory(args: List<String>, command: String): Pair<String, UndoManager> {
    if (args.size > 1) fail("Usage: $command [network]")
    val network = if (args.isEmpty()) {
        networkOf(current) ?: networkComponents.singleOrNull()?.network
            ?: fail(if (networkComponents.isEmpty()) "There is no network." else "Which network? Use cd or $command <network>.")
    } else {
        // A network, and not something in one, which would read as acting on the last change to that thing
        val node = resolve(args.single())
        (node.value as? NetworkComponent)?.network
            ?: fail("${node.name} is not a network. $command acts on a whole network, as in $command net1.")
    }
    val component = networkComponents.first { it.network === network }
    val history = panelOf(component)?.undoManager
        ?: fail("${component.name} has no window, which is where its undo history is kept.")
    return component.name to history
}

/**
 * Run an undo or redo to its end. A cancel does not stop it partway, which would leave the change half made and on
 * neither stack. It does stop if the canvas takes too long to catch up, and that is reported as what it is and not
 * as a cancel.
 */
private suspend fun <T> toTheEnd(command: String, block: suspend () -> T): T = try {
    withContext(NonCancellable) { block() }
} catch (e: TimeoutCancellationException) {
    fail("$command gave up waiting for the canvas, so the network may be only partly changed. Check it before going on.")
}

private fun describe(node: Node): String {
    val value = node.value
    val lines = mutableListOf("${node.label} (${value::class.simpleName})")
    propertyLines(editableObject(node), indent = "  ", nestedLevels = 1, lines)
    extraFacts(value).forEach { (key, fact) -> lines += "  $key: ${formatValue(fact)}" }
    return lines.joinToString("\n")
}

private fun propertyLines(obj: Any, indent: String, nestedLevels: Int, lines: MutableList<String>) {
    for (property in editablePropertiesOf(obj)) {
        lines += "$indent${property.name}: ${formatValue(property.value)}"
        val nested = property.value
        if (nestedLevels > 0 && nested is EditableObject) {
            propertyLines(nested, "$indent  ", nestedLevels - 1, lines)
        }
    }
}

private fun extraFacts(value: Any): Map<String, Any> = when (value) {
    is Workspace -> linkedMapOf(
        "time" to value.time,
        "running" to value.updater.isRunning,
        "components" to value.componentList.size
    )
    is NetworkComponent -> value.network.allModels.groupingBy { it::class.simpleName.orEmpty() }.eachCount()
    is WorkspaceComponent -> mapOf("contents" to (childrenOf(value)?.size ?: 0))
    is Neuron -> linkedMapOf("fanIn" to value.fanInUnsafe.size, "fanOut" to value.fanOutUnsafe.size)
    is Synapse -> linkedMapOf("source" to value.source.id.orEmpty(), "target" to value.target.id.orEmpty())
    else -> emptyMap()
}

/** The value of a name in a `where` condition or an expression about [node], or [Expression.MISSING]. */
fun valueOf(node: Node, name: String): Any? {
    if (name.equals("type", ignoreCase = true)) return node.value::class.simpleName
    val value = propertyValue(editableObject(node), name)
    if (value !== Expression.MISSING) return value
    return extraFacts(node.value)[name] ?: Expression.MISSING
}

private fun expressionContext(node: Node, index: Int, count: Int) = ExpressionContext(index, count) { valueOf(node, it) }

private fun readValue(node: Node, key: String): Any? =
    findProperty(editableObject(node), key)?.let { it.value ?: "none" } ?: extraFacts(node.value)[key]

private fun List<Node>.oneOfEachType() = distinctBy { it.value::class }

private fun settableNames(node: Node) = editablePropertiesOf(editableObject(node)).map { it.name }

/** Names that get, show, and where can read: the editable properties and the facts worked out for the object. */
private fun readableNames(node: Node) = settableNames(node) + extraFacts(node.value).keys

/**
 * Completions for the name of a property of what [path] refers to, or after a dot, of what one of its properties holds.
 * Settings after a dot are offered only where what they belong to is of one type (see [valuesAt]).
 *
 * @param names the names to offer for an object when there is no dot
 * @param given options entered earlier on the line
 */
private fun CommandShell.propertyCandidates(
    path: String,
    partial: String,
    suffix: String,
    names: (Node) -> List<String>,
    given: Map<String, String> = emptyMap()
): List<Candidate> {
    val nodes = resolveQuietly(path)
    val matches = if ("." in partial) nestedNames(nodes.map(::editableObject), partial, given, oneType = true)
    else looseMatches(nodes.oneOfEachType().flatMap(names).distinct(), partial)
    return matches.map { Candidate(it, suffix) }
}

/**
 * Completions for a word that is either a path or a property of the current location: its contents and its properties
 * that start with the word, or failing that those that match it loosely, or failing that paths from anywhere.
 */
private fun CommandShell.pathOrPropertyCandidates(partial: String, properties: () -> List<Candidate>): List<Candidate> {
    if (current.path.isEmpty() || '/' in partial) return pathCandidates(partial)
    val named = properties()
    // An object held by a property is both, and is offered as the property
    val here = localCandidates(partial).filter { path -> named.none { it.text == path.text } } + named
    return here.filter { it.text.startsWith(partial, ignoreCase = true) }.ifEmpty { here }.ifEmpty { pathCandidates(partial) }
}

/** The names that [typed], which has a dot in it, could be completed to, as far as they go from [objects]. */
private fun nestedNames(
    objects: List<Any>,
    typed: String,
    given: Map<String, String> = emptyMap(),
    oneType: Boolean = false
): List<String> {
    val holder = typed.substringBeforeLast(".")
    val names = valuesAt(objects, holder, given, oneType).distinctBy { it::class }
        .flatMap { owner -> editablePropertiesOf(owner).map { it.name } }.distinct()
    return looseMatches(names, typed.substringAfterLast(".")).map { "$holder.$it" }
}

/** The values to choose from for the property of [objects] that [key] names, which can have dots in it. */
private fun optionsFor(
    objects: List<Any>,
    key: String,
    given: Map<String, String> = emptyMap(),
    oneType: Boolean = false
): List<String> {
    val owners = if ("." in key) valuesAt(objects, key.substringBeforeLast("."), given, oneType) else objects
    return owners.distinctBy { it::class }.firstNotNullOfOrNull { findProperty(it, key.substringAfterLast(".")) }
        ?.let(::valueOptions).orEmpty()
}

private fun CommandShell.valueCandidates(path: String, partial: String, given: Map<String, String>): List<Candidate> {
    val key = partial.substringBefore("=")
    val options = optionsFor(resolveQuietly(path).map(::editableObject), key, given, oneType = true)
    return looseMatches(options, partial.substringAfter("=")).map { Candidate("$key=$it") }
}

/** The places and objects that the arguments before a `where` condition refer to. */
private fun CommandShell.conditionPlaces(args: List<String>): List<Node> =
    args.filter { '=' !in it }.flatMap { resolveQuietly(it.substringBefore(':')) }.ifEmpty { listOf(current) }

/** Kinds of object a `where` condition may be about: what the paths match, or what they contain if they are places. */
private fun CommandShell.conditionSubjects(args: List<String>): List<Node> =
    conditionPlaces(args).oneOfEachType().flatMap { node ->
        childrenOf(node.value)?.map { (name, child) -> Node(node.path + name, child) } ?: listOf(node)
    }.oneOfEachType()

/**
 * Every object a `where` condition may be about, for a name with a dot in it, since objects of one kind can differ in
 * what their properties hold. All of the types found count here: a condition is meant to tell objects apart, and one
 * that lacks the property does not match.
 */
private fun CommandShell.conditionObjects(args: List<String>): List<Any> =
    conditionPlaces(args).flatMap { childrenOf(it.value)?.values ?: listOf(it.value) }.map(::propertyOwner)

private fun CommandShell.conditionValues(args: List<String>, name: String): List<String> = when {
    name.equals("type", ignoreCase = true) -> conditionSubjects(args).mapNotNull { it.value::class.simpleName }.distinct()
    "." in name -> optionsFor(conditionObjects(args), name)
    else -> optionsFor(conditionSubjects(args).map(::editableObject), name)
}

private val comparisonWords = setOf("=", "==", "!=", "<", ">", "<=", ">=")
private val partialComparison = Regex("(.*?)([A-Za-z_][A-Za-z0-9_.]*)(!=|==|=)([^=<>!()]*)")
private val partialName = Regex("(.*[^A-Za-z0-9_.])?([A-Za-z_][A-Za-z0-9_.]*)?")
private val endsInComparison = Regex(".*[^=<>!]\\s*(=|==|!=|<|>|<=|>=)\\s*[^=<>!(\\s]+")

/** Whether [words] end with a whole comparison, after which `and` or `or` comes next. */
private fun endsComparison(words: List<String>): Boolean {
    val last = words.lastOrNull() ?: return false
    if (last in comparisonWords || last in setOf("and", "or", "not")) return false
    return endsInComparison.matches(last) || words.getOrNull(words.size - 2) in comparisonWords ||
            (last.first() in "=<>!" && words.size >= 2)
}

/**
 * Completions in a `where` condition: property names, `type`, and the facts worked out for objects; the values of a
 * property after `=`; and `and`, `or`, and `not` where they fit.
 */
private fun CommandShell.conditionCandidates(args: List<String>, prior: List<String>, partial: String): List<Candidate> {
    if (prior.lastOrNull() in setOf("=", "==", "!=")) {
        val name = prior.getOrNull(prior.size - 2) ?: return emptyList()
        return wordCandidates(conditionValues(args, name), partial)
    }
    partialComparison.matchEntire(partial)?.let { match ->
        val (head, name, operator, value) = match.destructured
        return looseMatches(conditionValues(args, name), value).map { Candidate("$head$name$operator$it", entry = "$head$name$operator${quoted(it)}") }
    }
    val match = partialName.matchEntire(partial) ?: return emptyList()
    val head = match.groupValues[1]
    val word = match.groupValues[2]
    if (head.isNotEmpty() && word.isEmpty()) return emptyList()
    if (head.isEmpty() && endsComparison(prior)) return wordCandidates(listOf("and", "or"), partial)
    if ("." in word) return nestedNames(conditionObjects(args), word).map { Candidate(head + it, "") }
    val subjects = conditionSubjects(args)
    val names = looseMatches((listOf("type") + subjects.flatMap(::readableNames)).distinct(), word)
        .map { Candidate(head + it, "") }
    val not = if (head.isEmpty() || head.endsWith("(")) wordCandidates(listOf("not"), word) else emptyList()
    return names + not.map { Candidate(head + it.text) }
}

private fun CommandShell.addableTypes(): List<String> =
    (listOf("neurons") + networkModelTypes.map { it.typeName } + attachedModelTypes.map { it.typeName }).distinct() +
            workspace.componentFactory.workspaceComponentTypes.map { normalized(it) }.sorted()

/** The type of component that [word] names in full, as the component factory knows it, or null. */
private fun CommandShell.componentType(word: String): String? {
    val wanted = normalized(COMPONENT_TYPE_ALIASES[normalized(word)] ?: word)
    return workspace.componentFactory.workspaceComponentTypes.firstOrNull { normalized(it) == wanted }
}

/**
 * The type that [word] names for add: the word itself, or the word without the s of a plural when only that names
 * something to add, as arrays does.
 */
private fun CommandShell.typeNamed(word: String): String {
    fun names(candidate: String) = normalized(candidate) in NEURON_WORDS || templateType(candidate) != null ||
            attachedTypes(candidate).isNotEmpty() || componentType(candidate) != null
    val singular = word.dropLast(1)
    return if (word.endsWith("s", ignoreCase = true) && !names(word) && names(singular)) singular else word
}

/**
 * The kinds of model that [word] names among those that start from a model already in the network, by the name of the
 * kind or its label in full, or by a name of the kind that stands alone, as array is for both. More than one kind
 * can share a name and differ in what they start from.
 */
private fun attachedTypes(word: String): List<AttachedModelType<*>> {
    val wanted = templateType(word)?.typeName ?: normalized(word)
    return attachedModelTypes.filter { it.typeName == wanted || normalized(it.label) == wanted }
}

/** What from= was given as among the words typed so far, or null. */
private fun fromPath(words: List<String>): String? =
    words.lastOrNull { it.startsWith("from=", ignoreCase = true) }?.substringAfter("=")

/** The option that is from=, however its letters are cased, or null. */
private fun fromKey(options: Map<String, String>): String? = options.keys.firstOrNull { it.equals("from", ignoreCase = true) }

/** Paths for from=, leaving out a model that none of [types] can start from. What holds other models stays in. */
private fun CommandShell.sourceCandidates(types: List<AttachedModelType<*>>, partial: String): List<Candidate> =
    pathCandidates(partial.substringAfter("=")) { value ->
        childrenOf(value) != null || types.any { it.sourceType.isInstance(value) }
    }.map { Candidate("from=${it.text}", it.suffix) }

/**
 * The kind of model that [word] names and that add makes from a template, by the name of the kind or its label in
 * full.
 */
private fun templateType(word: String): NetworkModelType? {
    val wanted = normalized(word)
    return networkModelTypes.firstOrNull { it.typeName == wanted || normalized(it.label) == wanted }
}

/**
 * What to say of settings that were set but are not used until something else is changed, or null if there are none.
 *
 * @param unused each change, with the property that disables what was set
 * @param count how many objects were set
 */
private fun unusedSettings(unused: List<Pair<PropertyChange, EditableProperty>>, count: Int): String? =
    unused.groupBy { (change, disabling) -> Triple(change.name, disabling.name, disabling.value) }.map { (key, found) ->
        val (name, disablingName, disablingValue) = key
        val remedy = "until $disablingName is set to ${disablingValue == false}."
        if (count == 1) {
            "Set $name to ${formatValue(found.first().first.newValue)}. Note that this will have no effect $remedy"
        } else {
            "Note that $name will have no effect on ${found.size} of these $remedy"
        }
    }.joinToString("\n").ifEmpty { null }

private fun settableProperties(template: EditableObject) = editablePropertiesOf(template).filterNot { it.displayOnly }

/** The settings of a template and their values, each as it would be typed. */
private fun settingsOf(template: EditableObject): String = settableProperties(template).joinToString(" ") { property ->
    val value = property.value
    // A value chosen from a list of types is typed as the name of its type
    val chosenFromTypes = value is CopyableObject && value.getTypeList() != null
    val text = if (chosenFromTypes) typeOptions(listOf(value!!.javaClass)).keys.single() else formatValue(value)
    "${property.name}=${quoted(text)}"
}

/** Options that add takes for any model made from a template, besides the settings of the template. */
private val MODEL_OPTIONS = listOf("label", "in")

/**
 * Apply to [template] the options that are settings of it, in the order given. Each is looked up as it is reached,
 * since an earlier option can change what a later one refers to, as layout=line does for layout.spacing. A setting
 * that is given is enabled if it was not (see [enableSettings]).
 *
 * @param index the position, from 0, of the model the template is for among the [count] being added
 * @return the options that are not settings of the template
 */
private fun applySettings(
    template: EditableObject,
    options: Map<String, String>,
    index: Int = 0,
    count: Int = 1
): Map<String, String> {
    val others = linkedMapOf<String, String>()
    val context = ExpressionContext(index, count) { propertyValue(template, it) }
    val changes = mutableListOf<PropertyChange>()
    for ((key, value) in options) {
        if (findProperty(template, key) == null) {
            others[key] = value
            continue
        }
        changes += assign(template, key, value, context)
        checkMinimum(template, key)
    }
    enableSettings(changes)
    return others
}

/** Enable what [changes] set, where another property disables it, unless that one was set by [changes] too. */
private fun enableSettings(changes: List<PropertyChange>) {
    for (change in changes) {
        val disabling = change.disabledBy() ?: continue
        if (changes.any { it.owner === change.owner && it.name == disabling.name }) continue
        assign(change.owner, disabling.name, (disabling.value == false).toString())
    }
}

/** Fail if the property of [template] that [key] names is below the least value its dialog allows. */
private fun checkMinimum(template: EditableObject, key: String) {
    val property = findProperty(template, key) ?: return
    val minimum = property.minimum ?: return
    val value = (property.value as? Number)?.toDouble() ?: return
    if (value < minimum) fail("${property.name} must be at least ${formatValue(minimum)}.")
}

/**
 * What can be typed next of the settings of [template], which is a new one that nothing typed has been applied to.
 *
 * @param otherOptions options the command takes besides the settings of the template
 */
private fun settingCandidates(
    template: EditableObject,
    otherOptions: List<String>,
    prior: List<String>,
    partial: String
): List<Candidate> {
    // What was typed so far is applied, so that what is offered next fits it. A value that can't be used yet is the
    // command's to report, not completion's.
    val given = Arguments.parse(prior.drop(1)).options
    runCatching { applySettings(template, given) }
    if ("=" in partial) {
        val key = partial.substringBefore("=")
        val options = findProperty(template, key)?.let(::valueOptions).orEmpty()
        return looseMatches(options, partial.substringAfter("=")).map { Candidate("$key=$it") }
    }
    val used = given.keys.map(::normalized)
    if ("." in partial) {
        return nestedNames(listOf(template), partial).filterNot { normalized(it) in used }.map { Candidate(it, "=") }
    }
    val names = (settableProperties(template).map { it.name } + otherOptions).filterNot { normalized(it) in used }
    return looseMatches(names, partial).map { Candidate(it, "=") }
}

/**
 * Add models of a kind that is made from a template, as many as the number after the type says. An option that names
 * a setting of the template goes to the template, and any other is a property of the model once it is made, such as
 * its label. Each model has a template of its own, so that no two share what a setting holds, such as a layout.
 */
private suspend fun CommandShell.addFromTemplate(type: NetworkModelType, arguments: Arguments): String {
    val settings = "Settings, with their defaults: ${settingsOf(type.newTemplate())}. A label and other properties of " +
            "the model itself can be given too."
    val count = countFrom(arguments.words.drop(1), "${type.typeName} takes its settings by name, as in key=value. $settings")
    val options = arguments.options.toMutableMap()
    val network = targetNetwork(options.remove("in"))
    val models = List(count) { index ->
        // Each can be a whole subnetwork, so a long run of them has to be stoppable
        currentCoroutineContext().ensureActive()
        val template = type.newTemplate()
        val modelOptions = applySettings(template, options, index, count)
        val model = try {
            template.create(network)
        } catch (e: IllegalArgumentException) {
            fail(e.message ?: "The ${type.label} could not be created.")
        } catch (e: IllegalStateException) {
            fail(e.message ?: "The ${type.label} could not be created.")
        }
        modelOptions.keys.firstOrNull { !hasOption(model, it) }?.let { fail("${type.typeName} has no setting $it. $settings") }
        enableSettings(modelOptions.flatMap { (key, value) -> assignOption(model, key, value, index, count) })
        model
    }
    addModels(network, models, "Add ${type.label}" + if (count > 1) " ($count)" else "")
    return "Added ${describeRange(models.map { it.id.orEmpty() })}."
}

/** Whether [key] is a property of [model], or, for a neuron collection, of its neurons. */
private fun hasOption(model: NetworkModel, key: String): Boolean = findProperty(model, key) != null ||
        (model is NeuronCollection && model.neuronList.firstOrNull()?.let { findProperty(it, key) } != null)

/**
 * Set a property of a new model. What a neuron collection does not have itself is set on each of its neurons, where
 * i is the position of the neuron in the collection.
 *
 * @param index the position of the model, from 0, among the [count] being added
 */
private fun assignOption(model: NetworkModel, key: String, value: String, index: Int, count: Int): List<PropertyChange> {
    if (model is NeuronCollection && findProperty(model, key) == null) {
        val neurons = model.neuronList
        return neurons.mapIndexed { at, neuron ->
            assign(neuron, key, value, ExpressionContext(at, neurons.size) { propertyValue(neuron, it) })
        }
    }
    return listOf(assign(model, key, value, ExpressionContext(index, count) { propertyValue(model, it) }))
}

/** Completion for a kind of model that starts from another: from= first, and once that is given, the settings. */
private fun CommandShell.attachedSettingCandidates(
    types: List<AttachedModelType<*>>,
    prior: List<String>,
    partial: String
): List<Candidate> {
    val source = fromPath(prior)?.let { resolveQuietly(it).singleOrNull() }
    if (source == null) {
        val canGiveFrom = "=" !in partial && prior.none { it.startsWith("in=", ignoreCase = true) } &&
                Arguments.parse(prior.drop(1)).words.isEmpty()
        return if (canGiveFrom) looseMatches(listOf("from"), partial).map { Candidate(it, "=") } else emptyList()
    }
    val creation = types.firstNotNullOfOrNull { it.startingFrom(source.value) } ?: return emptyList()
    return settingCandidates(creation.template, listOf("label"), prior, partial)
}

/**
 * Add a model of a kind that starts from one already in the network, given as from=, with what connects the two. As
 * for other kinds, an option that names a setting of the template goes to the template and any other is a property
 * of the new model. One is added at a time, since each would go in the same place beside the source.
 *
 * @param typeWord the kind as it was typed
 * @param types the kinds of that name, which differ in what they start from
 */
private suspend fun CommandShell.addFromSource(
    typeWord: String,
    types: List<AttachedModelType<*>>,
    arguments: Arguments
): String {
    if (types.isEmpty()) {
        fail("$typeWord does not start from another model. Those that do: ${attachedModelTypes.joinToString(", ") { it.typeName }}")
    }
    val options = arguments.options.toMutableMap()
    val fromPath = options.remove(fromKey(options)!!)!!
    val source = resolve(fromPath)
    val network = networkOf(source) ?: fail("${source.name} is not in a network.")
    if ("in" in options) fail("What is added from ${source.name} goes in its network, so in= is not used with from=.")
    val (type, creation) = types.firstNotNullOfOrNull { type -> type.startingFrom(source.value)?.let { type to it } }
        ?: fail("${types.first().typeName} starts from ${types.joinToString(" or ") { it.sourceLabel }}, which ${source.name} is not.")
    val template = creation.template
    val settings = settingsOf(template).let {
        if (it.isEmpty()) "It has no settings, though a label and other properties of the model itself can be given."
        else "Settings, with their defaults: $it. A label and other properties of the model itself can be given too."
    }
    if (arguments.words.size > 1) {
        fail("What starts from another model is added one at a time, so from= takes no count. ${type.typeName} takes " +
                "its settings by name, as in key=value. $settings")
    }
    val modelOptions = applySettings(template, options)
    // Making the models hooks them to the source, so they are made only once nothing can change the network, and
    // are deleted again if they are not going to be added
    val make: suspend () -> List<NetworkModel> = {
        if (resolveQuietly(fromPath).none { it.value === source.value }) fail("${source.name} is no longer there.")
        val models = try {
            creation.create()
        } catch (e: IllegalArgumentException) {
            fail(e.message ?: "The ${type.label} could not be created.")
        }
        val model = models.first()
        try {
            modelOptions.keys.firstOrNull { findProperty(model, it) == null }
                ?.let { fail("${type.typeName} has no setting $it. $settings") }
            enableSettings(modelOptions.map { (key, value) -> assign(model, key, value) })
        } catch (e: Exception) {
            models.asReversed().forEach { it.delete() }
            throw e
        }
        models
    }
    val description = "Add ${type.label} from ${(source.value as? NetworkModel)?.id ?: source.name}"
    val added = panelOf(network)?.makeAndAddWithUndo(description, make) ?: addUnrecorded(network, make())
    return "Added ${added.joinToString(" and ") { it.id.orEmpty() }}."
}

private suspend fun CommandShell.targetNetwork(inPath: String?): Network {
    if (inPath != null) {
        val node = resolve(inPath)
        return networkOf(node) ?: fail("${node.name} is not in a network.")
    }
    networkOf(current)?.let { return it }
    return networkComponents.singleOrNull()?.network
        ?: fail(if (networkComponents.isEmpty()) "There is no network. Use add network." else "Which network? Use cd or in=<network>.")
}

/**
 * Add [models] to [network] and record the addition, so that it can be undone.
 *
 * @param description what the addition is called in the undo history
 * @return the models that went in. One the network turns down, such as a synapse between neurons that are already
 * connected, is left out: it is not in the network, and deleting it to undo would unhook the synapse that is.
 */
private suspend fun CommandShell.addModels(network: Network, models: List<NetworkModel>, description: String): List<NetworkModel> {
    panelOf(network)?.let { return it.addWithUndo(models, description) }
    return addUnrecorded(network, models)
}

/**
 * Add [models] to a network that has no canvas, and so no undo history. All of them go in before any is waited
 * for, so that stopping the wait can't leave a model in the network without what connects it.
 *
 * @return the models that went in
 */
private suspend fun addUnrecorded(network: Network, models: List<NetworkModel>): List<NetworkModel> {
    val added = mutableListOf<NetworkModel>()
    models.flatMap { network.addModelWithParts(it) }.map { (model, pending) -> pending.also { added += model } }.awaitAll()
    return added
}

/**
 * How many to add: the one word after the type, or 1 if there is none.
 *
 * @param otherwise what to say besides, when the words are not a count, about what the type takes instead
 */
private fun countFrom(words: List<String>, otherwise: String? = null): Int {
    val besides = otherwise?.let { " $it" }.orEmpty()
    if (words.size > 1) fail("Expected one number, for how many to add.$besides")
    val word = words.firstOrNull() ?: return 1
    return word.toIntOrNull()?.takeIf { it > 0 }
        ?: fail("Count must be a positive whole number: $word" + if (otherwise == null) "" else ".$besides")
}

private fun layoutTypes() = typeOptions(Layout.TYPE_LIST)

private fun layoutFrom(word: String?): Layout {
    if (word == null) return GridLayout()
    return chooseOption(layoutTypes(), word, "layout").kotlin.callNoArgConstructor()
}

/** Neurons to arrange together, which are those of [collection] if it is given. */
private class LayoutGroup(val neurons: List<Neuron>, val collection: NeuronCollection? = null)

private suspend fun CommandShell.layOut(arguments: Arguments): String {
    if (arguments.words.size !in 1..2) fail("Usage: layout <path> [type] [key=value ...]")
    val path = arguments.words.first()
    val layout = layoutFrom(arguments.words.getOrNull(1))
    val defaults = settingsOf(layout)
    applySettings(layout, arguments.options).keys.firstOrNull()?.let {
        fail("${layout.name} layout has no setting $it. Settings, with their defaults: $defaults")
    }
    // Whatever has no neurons to arrange is skipped, so that a pattern like net1/* can be used
    val nodes = targets(path).filter { it.value is Neuron || it.value is NeuronCollection }
    if (nodes.isEmpty()) fail("Nothing to lay out in $path. Use neurons or neuron collections, as in net1/Neuron_*.")
    val histories = undoHistoriesOf(nodes)
    return holding(histories.values.toList()) {
        val arranged = nodes.groupBy { it.path.first() }.map { (componentName, found) ->
            arrange(layoutGroups(found), layout, histories[componentName])
        }
        markChanged(nodes)
        "Laid out ${arranged.sum()} neuron(s)."
    }
}

/** Each collection by itself, then the neurons that are in none of those collections together. */
private fun layoutGroups(nodes: List<Node>): List<LayoutGroup> {
    val collections = nodes.map { it.value }.filterIsInstance<NeuronCollection>().distinct()
    val inCollections = collections.flatMap { it.neuronList }.toSet()
    val others = nodes.map { it.value }.filterIsInstance<Neuron>().distinct().filter { it !in inCollections }
    return (collections.map { LayoutGroup(it.neuronList.toList(), it) } + LayoutGroup(others)).filter { it.neurons.isNotEmpty() }
}

/**
 * Apply [layout] to each of [groups], which are in one network, and record that in [history] if there is one. A
 * collection keeps the layout as its own, as it does when one is applied in the GUI.
 *
 * @return how many neurons were arranged
 */
private fun arrange(groups: List<LayoutGroup>, layout: Layout, history: UndoManager?): Int {
    val neurons = groups.flatMap { it.neurons }.distinct()
    val collections = groups.mapNotNull { it.collection }
    val locationsBefore = neurons.map { it.location }
    val layoutsBefore = collections.map { it.layout }
    groups.forEach { group ->
        val own = layout.copy()
        own.setInitialLocation(group.neurons.topLeftLocation)
        own.layoutNeurons(group.neurons)
        group.collection?.layout = own
    }
    val locationsAfter = neurons.map { it.location }
    val layoutsAfter = collections.map { it.layout }
    history?.addUndoableAction(
        description = "Lay out ${neurons.size} neuron(s)",
        undo = {
            neurons.zip(locationsBefore).forEach { (neuron, location) -> neuron.location = location }
            collections.zip(layoutsBefore).forEach { (collection, before) -> collection.layout = before }
        },
        redo = {
            neurons.zip(locationsAfter).forEach { (neuron, location) -> neuron.location = location }
            collections.zip(layoutsAfter).forEach { (collection, after) -> collection.layout = after }
        }
    )
    return neurons.size
}

private suspend fun CommandShell.addNeurons(arguments: Arguments): String {
    val options = arguments.options.toMutableMap()
    val network = targetNetwork(options.remove("in"))
    val layout = layoutFrom(options.remove("layout"))
    val count = countFrom(arguments.words.drop(1))
    val neurons = List(count) { index ->
        Neuron().apply {
            val context = ExpressionContext(index, count) { propertyValue(this, it) }
            enableSettings(options.map { (key, value) -> assign(this, key, value, context) })
        }
    }
    addModels(network, neurons, "Add ${neurons.size} neuron(s)")
    layout.setInitialLocation(neurons.topLeftLocation)
    layout.layoutNeurons(neurons)
    return "Added ${describeRange(neurons.map { it.id.orEmpty() })}."
}

private fun describeRange(ids: List<String>) = if (ids.size > 1) "${ids.first()} to ${ids.last()}" else ids.first()

/** Add components of [type]. The word after the type is how many, if it is a number, and otherwise the name of one. */
private fun CommandShell.addComponent(type: String, arguments: Arguments): String {
    val factoryName = componentType(type) ?: fail("Unknown type: $type. Types: ${addableTypes().joinToString(", ")}")
    if (arguments.words.size > 2) fail("Expected a name, or a number for how many to add. Put names containing spaces in quotes.")
    val word = arguments.words.getOrNull(1).orEmpty()
    val count = if (word.toIntOrNull() != null) countFrom(listOf(word)) else 1
    val name = if (word.toIntOrNull() != null) "" else word
    if ("/" in name) fail("Names can't contain /.")
    if (name.isNotEmpty() && workspace.getComponent(name) != null) fail("There is already a component named $name.")
    val added = List(count) { index ->
        val component = workspace.componentFactory.newWorkspaceComponent(factoryName)
        component.name = name
        val target = (component as? NetworkComponent)?.network ?: component
        enableSettings(arguments.options.map { (key, value) ->
            assign(target, key, value, ExpressionContext(index, count) { propertyValue(target, it) })
        })
        workspace.addWorkspaceComponent(component)
        component.name
    }
    return "Added ${added.joinToString(", ")}."
}

private suspend fun CommandShell.connect(arguments: Arguments): String {
    if (arguments.words.size !in 2..3) fail("Usage: connect <source> <target> [strategy] [key=value ...]")
    // Whatever can't be connected is skipped, so that a pattern like net1/* can be used. Neurons are connected if
    // both sides have some, and neuron arrays otherwise.
    val foundSources = targets(arguments.words[0])
    val foundDestinations = targets(arguments.words[1])
    if (!synapseConnection.joins(foundSources.models(), foundDestinations.models())) {
        val sourceLayers = foundSources.filter { weightMatrixConnection.canEnd(it) }
        val targetLayers = foundDestinations.filter { weightMatrixConnection.canEnd(it) }
        if (sourceLayers.isEmpty() || targetLayers.isEmpty()) {
            listOf(arguments.words[0] to foundSources, arguments.words[1] to foundDestinations).forEach { (path, found) ->
                if (found.none { synapseConnection.canEnd(it) || weightMatrixConnection.canEnd(it) }) {
                    fail("Nothing to connect in $path. Use neurons, collections, or neuron arrays.")
                }
            }
            fail("Neuron arrays can't be connected to single neurons, only to other arrays and to collections.")
        }
        val network = networkOf(sourceLayers.first()) ?: fail("${sourceLayers.first().name} is not in a network.")
        if (networkOf(targetLayers.first()) !== network) fail("Source and target must be in the same network.")
        return connectLayers(network, sourceLayers.models(), targetLayers.models(), arguments)
    }
    val sources = foundSources.filter { synapseConnection.canEnd(it) }
    val destinations = foundDestinations.filter { synapseConnection.canEnd(it) }
    val network = networkOf(sources.first()) ?: fail("${sources.first().name} is not in a network.")
    if (networkOf(destinations.first()) !== network) fail("Source and target must be in the same network.")
    val strategy = arguments.words.getOrNull(2)
        ?.let { chooseOption(typeOptions<ConnectionStrategy>(connectionTypes), it, "strategy").kotlin.callNoArgConstructor() }
        ?: AllToAll()
    val (strategyOptions, synapseOptions) = arguments.options.entries.partition { findProperty(strategy, it.key) != null }
    strategyOptions.forEach { (key, value) -> assign(strategy, key, value) }

    val sourceCollection = sources.singleOrNull()?.value as? NeuronCollection
    val targetCollection = destinations.singleOrNull()?.value as? NeuronCollection
    if (sourceCollection != null && targetCollection != null) {
        synapseGroupConnection.problem(listOf(sourceCollection), listOf(targetCollection))?.let {
            return "Added nothing: ${arguments.words[0]} and ${arguments.words[1]} are $it."
        }
        val group = SynapseGroup(sourceCollection, targetCollection, strategy)
        unhookingOnFailure(listOf(group)) {
            group.synapses.forEachIndexed { index, synapse -> configureSynapse(synapse, synapseOptions, index, group.synapses.size) }
        }
        addModels(network, listOf(group), "Connect neuron collections")
        return "Added ${group.id} with ${group.synapses.size} synapse(s)."
    }
    val synapses = strategy.connectNeurons(synapseConnection.endsIn(sources.models()), synapseConnection.endsIn(destinations.models()))
    unhookingOnFailure(synapses) {
        synapses.forEachIndexed { index, synapse -> configureSynapse(synapse, synapseOptions, index, synapses.size) }
    }
    val added = addModels(network, synapses, "Connect neurons")
    return "Added ${added.size} synapse(s)."
}

/** Joins each source layer to each target layer with a weight matrix, as connecting selected arrays does in the GUI. */
private suspend fun CommandShell.connectLayers(network: Network, sources: List<NetworkModel>, targets: List<NetworkModel>, arguments: Arguments): String {
    if (arguments.words.size > 2) fail("Arrays are joined by a weight matrix, so no strategy is used: ${arguments.words[2]}")
    val matrices = weightMatrixConnection.openPairs(sources, targets).map { (source, target) -> WeightMatrix(source, target) }
    unhookingOnFailure(matrices) {
        matrices.forEach { matrix -> arguments.options.forEach { (key, value) -> assign(matrix, key, value) } }
    }
    addModels(network, matrices, "Connect neuron arrays")
    return if (matrices.size == 1) "Added ${matrices.single().id}." else "Added ${matrices.size} weight matrices."
}

/**
 * Run [configure] on [connections] that are not in the network yet. Making a connection hooks it to what it joins, so
 * if configuring fails they are deleted, which leaves the same things free to be connected by another try.
 */
private suspend fun unhookingOnFailure(connections: List<NetworkModel>, configure: () -> Unit) {
    try {
        configure()
    } catch (e: Exception) {
        connections.asReversed().forEach { it.delete() }
        throw e
    }
}

private fun configureSynapse(synapse: Synapse, options: List<Map.Entry<String, String>>, index: Int, count: Int) {
    val context = ExpressionContext(index, count) { propertyValue(synapse, it) }
    options.forEach { (key, value) -> assign(synapse, key, value, context) }
}

private fun List<Node>.models(): List<NetworkModel> = mapNotNull { it.value as? NetworkModel }

private fun ConnectionKind<*>.canEnd(node: Node) = node.value is NetworkModel && endsIn(listOf(node.value)).isNotEmpty()

/**
 * The [keys] that can be set on [obj]. A key reached through a dot whose owner is also set on the line, as
 * updateRule.slope is by updateRule=Sigmoidal, counts if the owner can be set, since what it reaches is not there yet.
 */
private fun settableKeys(obj: Any, keys: Collection<String>): Set<String> {
    val replaced = keys.filter { "." !in it }.mapNotNull { findProperty(obj, it)?.name }.toSet()
    return keys.filter { key ->
        val owner = findProperty(obj, key.substringBefore("."))
        if ("." in key && owner?.name in replaced) owner != null else findProperty(obj, key) != null
    }.toSet()
}

private fun attributeContainer(node: Node): AttributeContainer =
    node.value as? AttributeContainer ?: fail("${node.name} can't be coupled. Use a neuron, synapse, plot series, or similar.")

/** Completions for the attribute after the colon in `path:attribute`, among what the path produces or consumes. */
private fun CommandShell.attributeCandidates(partial: String, producing: Boolean): List<Candidate> {
    val path = partial.substringBeforeLast(":")
    val containers = resolveQuietly(path).mapNotNull { it.value as? AttributeContainer }.distinctBy { it::class }
    val names = with(workspace.couplingManager) {
        containers.flatMap { container -> (if (producing) container.producers else container.consumers).map(::attributeName) }
    }.distinct()
    return looseMatches(names, partial.substringAfterLast(":")).map { Candidate("$path:$it") }
}

private fun attributeName(attribute: Attribute): String {
    val method = attribute.method.name
    val stem = listOf("get", "set", "is").firstOrNull { method.startsWith(it) && method.length > it.length }
        ?.let { method.removePrefix(it) } ?: method
    return stem.replaceFirstChar { it.lowercase() }
}

private suspend fun CommandShell.couple(producerText: String, consumerText: String): String {
    val (producerPath, producerAttribute) = splitEndpoint(producerText)
    val (consumerPath, consumerAttribute) = splitEndpoint(consumerText)
    val producers = targets(producerPath).map(::attributeContainer)
    val consumers = targets(consumerPath).map(::attributeContainer)
    val pairs = when {
        producers.size == consumers.size -> producers.zip(consumers)
        producers.size == 1 -> consumers.map { producers.single() to it }
        consumers.size == 1 -> producers.map { it to consumers.single() }
        else -> fail("Can't pair ${producers.size} producers with ${consumers.size} consumers.")
    }
    val couplings = pairs.map { (producer, consumer) -> coupleOne(producer, producerAttribute, consumer, consumerAttribute) }
    return couplings.singleOrNull()?.id ?: "Added ${couplings.size} couplings."
}

private fun splitEndpoint(text: String): Pair<String, String?> =
    if (":" in text) text.substringBeforeLast(":") to text.substringAfterLast(":") else text to null

private fun CommandShell.coupleOne(
    producingContainer: AttributeContainer,
    producerAttribute: String?,
    consumingContainer: AttributeContainer,
    consumerAttribute: String?
): Coupling = with(workspace.couplingManager) {
    val producerOptions: List<Producer> = producingContainer.producers.toList().named(producerAttribute, producingContainer)
    val consumerOptions: List<Consumer> = consumingContainer.consumers.toList().named(consumerAttribute, consumingContainer)
    val (producer, consumer) = producerOptions
        .flatMap { p -> consumerOptions.map { c -> p to c } }
        .filter { (p, c) -> attributeTypesMatch(p.type, c.type) }
        .minByOrNull { (p, c) -> p.priority + c.priority + (if (p.type == String::class.java) 1 else 0) }
        ?: fail("No compatible attributes between ${producingContainer.id} and ${consumingContainer.id}. See attrs.")
    createCoupling(producer, consumer)
}

private fun <T : Attribute> List<T>.named(attribute: String?, container: AttributeContainer): List<T> {
    if (attribute == null) return this
    val wanted = normalized(attribute)
    return filter { normalized(attributeName(it)) == wanted }.ifEmpty {
        val close = looseMatches(map { attributeName(it) }.distinct(), attribute)
        fail("${container.id} has no attribute $attribute." +
                (if (close.isEmpty()) "" else " Did you mean ${close.joinToString(", ")}?") + " See attrs.")
    }
}

/** @param force whether to remove components that have unsaved changes */
private suspend fun CommandShell.remove(nodes: List<Node>, force: Boolean): String {
    val components = nodes.mapNotNull { it.value as? WorkspaceComponent }
    val modelNodes = nodes.filter { it.value is NetworkModel }
    nodes.firstOrNull { it.value !is WorkspaceComponent && it.value !is NetworkModel }?.let { fail("${it.name} can't be removed.") }
    if (!force) {
        components.firstOrNull { it.hasChangedSinceLastSave() }
            ?.let { fail("${it.name} has unsaved changes. Save it first, or use rm <path> force.") }
    }
    for ((network, group) in modelNodes.groupBy { networkOf(it) ?: fail("${it.name} is not in a network.") }) {
        val models = group.map { it.value as NetworkModel }
        val protectedModels = network.subnetworkProtectedModels(models)
        if (protectedModels.isNotEmpty()) fail("${protectedModels.first().displayName} is part of a larger structure and can't be removed by itself.")
        val panel = panelOf(network)
        if (panel != null) panel.deleteWithUndo(models) { "Remove $it object(s)" } else network.deleteModels(models)
    }
    components.forEach { it.close() }
    return "Removed ${nodes.size} object(s)."
}

private fun modelsIn(nodes: List<Node>): List<NetworkModel> = nodes.flatMap { node ->
    when (val value = node.value) {
        is NetworkComponent -> value.network.allModels.toList()
        is NetworkModel -> listOf(value)
        else -> fail("${node.name} has no network models.")
    }
}

/** Stops the workspace, then fails if replacing it would lose work, unless [force] is given. */
private fun CommandShell.requireSafeToReplace(force: Boolean, forceUsage: String) {
    workspace.stop()
    if (!force && workspace.componentList.isNotEmpty() && workspace.hasUnsavedWork()) {
        fail("There are unsaved changes. Save first, or use $forceUsage.")
    }
}
