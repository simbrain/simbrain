/**
 * The Simbrain command language: a line is a command name followed by words and `key=value` options, and the workspace
 * is navigated like a filesystem of components and their contents. A bare name is found wherever it is, as long as it
 * is in only one place. Names are given in full, in any case: a command never acts on a guess at what a partial or
 * approximate name means, and completion is where such a name is turned into a real one (see [looseMatches]).
 * Paths may use `*`, `?`, `**`, and shell-style `{1..10}` ranges, and `@` stands for what is
 * selected in the GUI. A path can go on from a model into the objects its properties hold, as in
 * `net1/Neuron_1/updateRule`, but only by name: patterns and searches stop at the model (see [membersOf]).
 * A `where` condition at the end of a line filters what a command acts on, and numeric values
 * can be expressions evaluated for each object (see `Expressions.kt`). Output can be filtered with `| grep`. There
 * are deliberately no variables or loops. A line that fails in a known natural but unsupported way, such as
 * `add 10 neurons`, gets the supported form suggested (see [Correction]).
 *
 * [CommandShell] parses lines, tracks the current location, resolves paths, and completes partial input. The commands
 * themselves are declared with [commands] in `WorkspaceCommands.kt`.
 */
package org.simbrain.console

import kotlinx.coroutines.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Network
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.NeuronCollection
import org.simbrain.network.core.SynapseGroup
import org.simbrain.network.desktop.NetworkDesktopComponent
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.subnetworks.Subnetwork
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.WorkspaceComponent
import org.simbrain.workspace.gui.SimbrainDesktop
import java.lang.reflect.InvocationTargetException
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs

private const val MAX_LISTED = 500
private const val MAX_PLACES = 5
private const val MAX_COMPLETIONS_EVERYWHERE = 50
private const val MAX_EXPANSION = 100_000
private const val PROGRESS_INTERVAL = 256
private const val SEARCH_REPORT_INTERVAL = 1024

/** A problem with what the user entered. The message is shown as is. */
class CommandException(message: String) : Exception(message)

fun fail(message: String): Nothing = throw CommandException(message)

/**
 * A possible completion.
 *
 * @param text what to insert
 * @param suffix what follows it when it is the only match: a space to start the next word, `/` to continue a path, or
 * `=` to supply a value
 * @param entry how the text is typed, where putting all of it in quotes is not what is needed
 */
class Candidate(val text: String, val suffix: String = " ", val entry: String? = null)

/** Offers completions for a word, given the words before it. */
typealias Completer = CommandShell.(priorArgs: List<String>, partial: String) -> List<Candidate>

val noCompletion: Completer = { _, _ -> emptyList() }

/**
 * Offers completions for a word in a `where` condition, given the command's arguments before `where` and the words of
 * the condition before the one being completed.
 */
typealias ConditionCompleter = CommandShell.(args: List<String>, priorWords: List<String>, partial: String) -> List<Candidate>
val pathCompletion: Completer = { _, partial -> pathCandidates(partial) }
val commandCompletion: Completer = { _, partial -> wordCandidates(registry.all.map { it.name }, partial) }

/**
 * An example in help: what it does, then lines that can be copied and pasted back to run it. The description is shown
 * as a comment, so it can be copied along with the lines.
 */
class Example(val description: String, vararg lines: String) {
    val lines: List<String> = lines.toList()

    override fun toString() = plainText(styled())

    /** The description as a comment, then the commands in bold, as they appear when typed. */
    fun styled() = (listOf("# $description") + lines.map(::bold)).joinToString("\n")
}

/** The command lines of these examples alone, one per line in bold, with a line that repeats shown once. */
fun List<Example>.compact() = flatMap { it.lines }.distinct().joinToString("\n", transform = ::bold)

private const val BOLD_START = '\u0001'
private const val BOLD_END = '\u0002'

/** Marks text to be shown in bold by a terminal. [CommandShell.execute] removes the marks. */
fun bold(text: String) = "$BOLD_START$text$BOLD_END"

fun plainText(styled: String) = styled.filterNot { it == BOLD_START || it == BOLD_END }

/** The pieces of text marked with [bold], each with whether it is bold. */
fun styledSegments(styled: String): List<Pair<String, Boolean>> =
    Regex("$BOLD_START([^$BOLD_END]*)$BOLD_END|[^$BOLD_START]+").findAll(styled).map { match ->
        if (match.value.startsWith(BOLD_START)) match.groupValues[1] to true else match.value to false
    }.toList()

/**
 * @param group the heading it appears under in help
 * @param listsItems if true, the action returns one item per line, which are shown side by side unless piped
 * @param immediate if true, the command runs as soon as it is entered instead of waiting for earlier commands, as
 * `stop` must
 * @param takesWhere whether a `where` condition at the end of the line filters what the command acts on
 * @param pathsOf which of the arguments before `where` can be paths, for completing the condition
 * @param aliases shorter names that run the same command
 */
class Command(
    val name: String,
    val aliases: List<String>,
    val usage: String,
    val description: String,
    val group: String,
    val examples: List<Example>,
    val listsItems: Boolean,
    val immediate: Boolean,
    val takesWhere: Boolean,
    val pathsOf: (args: List<String>) -> List<String>,
    val completer: Completer,
    val action: suspend CommandShell.(args: List<String>) -> String
)

/**
 * A natural but unsupported way of writing a line, and how to write it instead. When a line fails, every correction
 * whose pattern is found in it is made in turn, and the result is suggested in place of the problem.
 *
 * @param pattern a regular expression matched against the line, ignoring case
 * @param replacement what replaces the match, where $1 and so on are the pattern's groups
 */
class Correction(pattern: String, val replacement: String) {
    val pattern = Regex(pattern, RegexOption.IGNORE_CASE)
}

class CommandRegistry {

    private val commandsByName = linkedMapOf<String, Command>()

    private val commandsByAlias = hashMapOf<String, Command>()

    val all: Collection<Command> get() = commandsByName.values

    operator fun get(name: String): Command? = commandsByName[name] ?: commandsByAlias[name]

    var conditionCompleter: ConditionCompleter = { _, _, _ -> emptyList() }

    var corrections: List<Correction> = emptyList()

    fun command(
        name: String,
        aliases: List<String> = emptyList(),
        usage: String = name,
        description: String,
        group: String = "",
        examples: List<Example> = emptyList(),
        listsItems: Boolean = false,
        immediate: Boolean = false,
        takesWhere: Boolean = false,
        pathsOf: (args: List<String>) -> List<String> = { it },
        completer: Completer = noCompletion,
        action: suspend CommandShell.(args: List<String>) -> String
    ) {
        val command = Command(name, aliases, usage, description, group, examples, listsItems, immediate, takesWhere, pathsOf, completer, action)
        commandsByName[name] = command
        aliases.forEach { commandsByAlias[it] = command }
    }
}

fun commands(block: CommandRegistry.() -> Unit) = CommandRegistry().apply(block)

/**
 * A location in the workspace: the names leading to it and the object found there.
 *
 * @param holder for an object reached through a property, the node whose property holds it
 */
class Node(val path: List<String>, val value: Any, private val holder: Node? = null) {

    val name: String get() = path.lastOrNull() ?: "Workspace"

    /**
     * The name to list this under among others. What a property holds has the same name in every model, so it is
     * listed with the model it belongs to, as in Neuron_1/updateRule.
     */
    val label: String get() = if (holder == null) name else "${holder.label}/$name"

    /** The object this is, or the model it belongs to if it is held by a property. */
    val model: Any get() = holder?.model ?: value

    /** The names of the properties that lead from [model] to this, or none if it is not held by one. */
    val propertyPath: List<String> get() = if (holder == null) emptyList() else holder.propertyPath + name
}

/**
 * What running a line gave.
 *
 * @param text what to show for it
 * @param failed whether the text reports a problem with the line rather than what it did
 */
class Outcome(val text: String, val failed: Boolean)

/**
 * @param line the line after completion
 * @param options the possible completions, as they would be typed, when there is more than one
 */
class Completion(val line: String, val options: List<String>)

/**
 * @param desktop the desktop, if there is one. Commands that need a GUI report that they cannot run without it.
 * @param networkPanel the canvas a network is shown on, if it has one
 * @param selectedModels what `@` refers to
 */
class CommandShell(
    val workspace: Workspace,
    val desktop: SimbrainDesktop? = null,
    val registry: CommandRegistry = workspaceCommands,
    private val networkPanel: suspend (NetworkComponent) -> NetworkPanel? = { desktopPanel(desktop, it) },
    private val selectedModels: suspend () -> List<NetworkModel> = { desktopSelection(workspace, desktop) }
) {

    @Volatile
    private var currentPath: List<String> = emptyList()

    /**
     * Set for a shell in a Console window, which is part of the workspace and closes when the workspace is replaced.
     * Commands that replace the workspace are sent here instead, to run in the desktop's Terminal tab.
     */
    var relayToTerminal: ((String) -> Unit)? = null

    /** Called by the `cls` command. */
    var onClearScreen: () -> Unit = {}

    /**
     * What the `history` command lists: the lines entered at the console this shell runs in, which records them. A
     * shell without a console has none. Read on the event thread.
     */
    var history = CommandHistory()

    /** How far the running command has got, if it reports progress. Cleared by whoever starts a command. */
    @Volatile
    var progress: Progress? = null

    private val root get() = Node(emptyList(), workspace)

    val prompt: String get() = current.path.joinToString("/") + "> "

    /** The current location, which falls back to the workspace if what it pointed to has been removed or renamed. */
    val current: Node
        get() = walk(root, currentPath).singleOrNull() ?: root.also { currentPath = emptyList() }

    /**
     * Run a line and return the text to show for it, which is empty when there is nothing to say. Problems with the
     * line or the command are returned as text as well.
     */
    suspend fun execute(line: String): String = plainText(executeStyled(line))

    /** Like [execute], but parts of the text that should be bold are marked with [bold]. */
    suspend fun executeStyled(line: String): String = outcomeOf(line).text

    /** Like [executeStyled], and also says whether the text reports a problem. */
    suspend fun outcomeOf(line: String): Outcome {
        return try {
            Outcome(runLine(line), failed = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome(problemText(e), failed = true)
        }
    }

    /** The canvas that [component] is shown on, or null if it has none, as when there is no desktop. */
    suspend fun panelOf(component: NetworkComponent): NetworkPanel? = networkPanel(component)

    /** The canvas that [network] is shown on, or null if it has none. Its undo stack is where changes are recorded. */
    suspend fun panelOf(network: Network): NetworkPanel? =
        networkComponents.firstOrNull { it.network === network }?.let { panelOf(it) }

    /** Run a line, throwing a [CommandException] for a problem instead of returning it as text. */
    internal suspend fun executeOrThrow(line: String): String = runLine(line)

    /** Whether [line] is a command that should not wait for earlier ones. */
    fun isImmediate(line: String): Boolean =
        runCatching { parseLine(line).words.firstOrNull()?.let { registry[it]?.immediate } }.getOrNull() == true

    private fun problemText(e: Exception): String {
        if (e is CommandException) return e.message.orEmpty()
        val cause = (e as? InvocationTargetException)?.targetException ?: e
        return "Error: ${cause.message ?: cause::class.simpleName}"
    }

    private suspend fun runLine(line: String): String = try {
        runCommand(line)
    } catch (e: CommandException) {
        val corrected = corrected(line) ?: throw e
        fail("Did you mean: ${bold(corrected)}")
    }

    /** The line with the corrections that apply to it made, or null if none applies. */
    private fun corrected(line: String): String? {
        val entered = line.trim()
        val corrected = registry.corrections.fold(entered) { text, correction -> correction.pattern.replace(text, correction.replacement) }
        return corrected.takeIf { it != entered }
    }

    private suspend fun runCommand(line: String): String {
        val parsed = parseLine(line)
        val name = parsed.words.firstOrNull() ?: return ""
        val command = registry[name] ?: fail("Unknown command: $name. Enter help for a list.")
        // For a command that takes no condition, where as the last word is an ordinary word, as in help where
        val whereAt = parsed.words.indexOf("where").takeIf { it > 0 && (command.takesWhere || it < parsed.words.lastIndex) }
        val args = parsed.words.subList(1, whereAt ?: parsed.words.size)
        val condition = whereAt?.let { at ->
            if (!command.takesWhere) fail("$name can't be used with where.")
            val text = parsed.conditionAfter(at).ifBlank { fail("Expected a condition after where.") }
            WhereCondition(Expression.parse(text))
        }
        val output = withContext(condition ?: EmptyCoroutineContext) { command.action(this@CommandShell, args) }
        return when {
            parsed.filter != null -> output.lines().filter { plainText(it).contains(parsed.filter, ignoreCase = true) }.joinToString("\n")
            command.listsItems -> sideBySide(output.lines())
            else -> output
        }
    }

    private fun sideBySide(items: List<String>): String {
        val shown = items.take(MAX_LISTED).joinToString("  ")
        return if (items.size > MAX_LISTED) "$shown\n... and ${items.size - MAX_LISTED} more. Narrow with a longer path or where." else shown
    }

    /** Find the one thing a path refers to. */
    suspend fun resolve(path: String): Node {
        val found = resolveAll(path)
        return when (found.size) {
            0 -> fail(notFound(path))
            1 -> found.single()
            else -> fail("$path matches ${found.size} things. Expected one.")
        }
    }

    /**
     * Find everything a path refers to. A path starting with `/` is from the workspace, any other from [current]. A
     * name that is not found there is looked for everywhere, and must then be in only one place. `*` and `?` match
     * within one level, `**` matches any number of levels, and `{1..3}` or `{a,b}` stands for each of its values.
     */
    suspend fun resolveAll(path: String): List<Node> = find(path, searchTick())

    /** Like [resolveAll] but empty rather than failing, and not cancellable. For completion. */
    fun resolveQuietly(path: String): List<Node> = runCatching { find(path) {} }.getOrDefault(emptyList())

    /**
     * Run [action] on each item, reporting progress and letting the command be cancelled. For commands that may act
     * on many objects.
     */
    suspend fun <T> forEachWithProgress(items: List<T>, what: String, action: suspend (T) -> Unit) {
        items.forEachIndexed { index, item ->
            if (index % PROGRESS_INTERVAL == 0) {
                yield()
                progress = Progress(what, index, items.size)
            }
            action(item)
        }
    }

    private fun find(path: String, tick: () -> Unit): List<Node> {
        val lookup = Lookup(tick)
        val start = current
        val paths = expandBraces(path)
        val local = paths.flatMap { walkPath(start, it, lookup) }
        if (local.isNotEmpty() || !searchesEverywhere(path)) return distinctValues(local)
        return distinctValues(paths.flatMap { searchEverywhere(it, lookup) })
    }

    private fun walkPath(start: Node, path: String, lookup: Lookup): List<Node> {
        lookup.tick()
        return walk(if (path.startsWith("/")) root else start, path.split("/").filter { it.isNotEmpty() }, lookup)
    }

    /** Whether a path not found from the current location is looked for everywhere: a relative path starting with a name. */
    private fun searchesEverywhere(path: String): Boolean {
        val first = path.split("/").firstOrNull { it.isNotEmpty() } ?: return false
        return !path.startsWith("/") && first !in listOf(".", "..", "**") && !isPattern(first)
    }

    private fun searchEverywhere(path: String, lookup: Lookup): List<Node> {
        lookup.tick()
        val segments = path.split("/").filter { it.isNotEmpty() }
        val starts = distinctValues(lookup.everythingNamed(segments.first()) { descendants(root, lookup) })
        val found = starts.map { walk(it, segments.drop(1), lookup) }.filter { it.isNotEmpty() }
        if (found.size > 1) {
            val places = found.map { it.first().path.joinToString("/") }
            fail("$path is in ${places.size} places: ${places.take(MAX_PLACES).joinToString(", ")}" +
                    (if (places.size > MAX_PLACES) ", ..." else "") + ". Use a longer path.")
        }
        return found.singleOrNull().orEmpty()
    }

    /** Counts the objects a search visits, reporting progress and stopping if the command is cancelled. */
    private suspend fun searchTick(): () -> Unit {
        val job = currentCoroutineContext()[Job]
        var searched = 0
        return {
            if (++searched % SEARCH_REPORT_INTERVAL == 0) {
                job?.ensureActive()
                progress = Progress("Searching", searched)
            }
        }
    }

    /** Says that nothing has this path, and what it may have been meant to be. */
    fun notFound(path: String): String {
        if (isPattern(path)) {
            return if (!path.startsWith("/") && !path.startsWith("**")) "Not found: $path. To look everywhere, use **/$path." else "Not found: $path"
        }
        val close = runCatching { pathCandidates(path) }.getOrDefault(emptyList()).map { quoted(it.text) }
        if (close.isEmpty()) return "Not found: $path"
        return "Not found: $path. Did you mean ${close.take(MAX_PLACES).joinToString(", ")}" +
                (if (close.size > MAX_PLACES) ", ..." else "") + "? Tab completes names."
    }

    /**
     * Find what a command acts on: what a path refers to, or the GUI selection for `@`, filtered by the command's
     * `where` condition if it has one.
     */
    suspend fun targets(path: String): List<Node> {
        val found = if (path == "@") selection() else resolveAll(path).ifEmpty { fail(notFound(path)) }
        return applyWhere(found).ifEmpty { fail("Nothing matches the condition.") }
    }

    /** The models selected in the GUI. */
    suspend fun selection(): List<Node> {
        val selected = selectedModels().ifEmpty { fail("Nothing is selected.") }
        val nodesByModel = IdentityHashMap<Any, Node>()
        networkComponents.forEach { component ->
            descendants(Node(listOf(component.name), component)).forEach { nodesByModel.putIfAbsent(it.value, it) }
        }
        return selected.map { model -> nodesByModel[model] ?: Node(listOf(model.id.orEmpty()), model) }
    }

    /** Keep the nodes that meet the running command's `where` condition, or all of them if there is none. */
    suspend fun applyWhere(nodes: List<Node>): List<Node> {
        val condition = currentCoroutineContext()[WhereCondition]?.expression ?: return nodes
        val found = ConcurrentHashMap.newKeySet<String>()
        val kept = buildList {
            forEachWithProgress(nodes, "Checking") { node ->
                val context = ExpressionContext { name -> valueOf(node, name).also { if (it !== Expression.MISSING) found += name } }
                if (condition.test(context)) add(node)
            }
        }
        val unknown = condition.missingNames - found
        if (kept.isEmpty() && unknown.isNotEmpty()) fail("Nothing has a property called ${unknown.first()}. Use show to see property names.")
        return kept
    }

    /**
     * Everything below [node], each before its own contents. A neuron in a collection appears under both.
     *
     * @param tick called for each object visited
     */
    fun descendants(node: Node, tick: () -> Unit = {}): Sequence<Node> = descendants(node, Lookup(tick))

    private fun descendants(node: Node, lookup: Lookup): Sequence<Node> = sequence {
        val children = lookup.contentsOf(node.value) ?: return@sequence
        for ((name, child) in children) {
            lookup.tick()
            val childNode = Node(node.path + name, child)
            yield(childNode)
            yieldAll(descendants(childNode, lookup))
        }
    }

    val networkComponents: List<NetworkComponent>
        get() = workspace.componentList.filterIsInstance<NetworkComponent>()

    /** The network that a node is in, if any. */
    fun networkOf(node: Node): Network? =
        networkComponents.firstOrNull { it.name == node.path.firstOrNull() }?.network

    fun changeLocation(node: Node) {
        currentPath = node.path
    }

    /** Complete the last word of [line]: a command name if it is the first word, otherwise as its command specifies. */
    fun complete(line: String): Completion {
        val scanned = scan(line)
        if (scanned.pipes.isNotEmpty()) return Completion(line, emptyList())
        val tokenStart = scanned.lastTokenStart ?: line.length
        val partial = if (scanned.lastTokenStart != null) scanned.tokens.last() else ""
        val priorTokens = if (scanned.lastTokenStart != null) scanned.tokens.dropLast(1) else scanned.tokens

        val command = priorTokens.firstOrNull()?.let { registry[it] }
        val whereAt = priorTokens.indexOf("where")
        val candidates = when {
            priorTokens.isEmpty() -> wordCandidates(registry.all.map { it.name }, partial)
            command == null -> emptyList()
            command.takesWhere && whereAt > 0 ->
                registry.conditionCompleter(this, command.pathsOf(priorTokens.subList(1, whereAt)), priorTokens.drop(whereAt + 1), partial)
            else -> command.completer(this, priorTokens.drop(1), partial)
        }

        val head = line.substring(0, tokenStart)
        return when (candidates.size) {
            0 -> Completion(line, emptyList())
            1 -> {
                val only = candidates.single()
                val completed = when {
                    only.entry != null -> only.entry + only.suffix
                    only.suffix.isBlank() -> quoted(only.text) + only.suffix
                    else -> quoted(only.text + only.suffix)
                }
                Completion(head + completed, emptyList())
            }
            else -> {
                val common = candidates.map { it.text }.reduce { a, b -> a.commonPrefixWith(b, ignoreCase = true) }
                // Part of an entry with quotes inside it can't be typed past its first space until the rest is known
                val shared = if (candidates.any { it.entry != null }) common.takeWhile { !it.isWhitespace() } else common
                val completed = if (shared.length > partial.length) head + quoted(shared) else line
                Completion(completed, candidates.map { it.entry ?: quoted(it.text) })
            }
        }
    }

    fun wordCandidates(words: Collection<String>, partial: String) = looseMatches(words, partial).map { Candidate(it) }

    /**
     * Completions for a path: what the last part of it could mean among the contents of what comes before, or for a
     * name by itself that is not in the current location, where it could be anywhere in the workspace.
     *
     * @param accepts whether a path to this object is worth offering. It is given each object once, so a command
     * can leave out what it has no use for without looking every path up again.
     */
    fun pathCandidates(partial: String, accepts: (Any) -> Boolean = { true }): List<Candidate> =
        localCandidates(partial, accepts).ifEmpty { if ('/' in partial) emptyList() else candidatesEverywhere(partial, accepts) }

    /** Like [pathCandidates], but without looking beyond the place the path is in. */
    fun localCandidates(partial: String, accepts: (Any) -> Boolean = { true }): List<Candidate> {
        val prefix = partial.substring(0, partial.lastIndexOf('/') + 1)
        val parent = if (prefix.isEmpty()) current else resolveQuietly(prefix).singleOrNull() ?: return emptyList()
        val children = childrenOf(parent.value).orEmpty()
        val typed = partial.removePrefix(prefix)
        fun matchesIn(things: Map<String, Any>) = looseMatches(things.keys, typed).filter { accepts(things.getValue(it)) }
            .map { name -> Candidate(prefix + name, if (childrenOf(things.getValue(name)) != null) "/" else " ") }
        return matchesIn(children).ifEmpty { matchesIn(membersOf(parent.value)) }
    }

    private fun candidatesEverywhere(typed: String, accepts: (Any) -> Boolean): List<Candidate> {
        val wanted = normalized(typed)
        if (wanted.isEmpty()) return emptyList()
        fun names(node: Node) = listOfNotNull(node.name, (node.value as? NetworkModel)?.label).map(::normalized)
        fun matching(test: (String) -> Boolean) = distinctValues(
            descendants(root).filter { node -> names(node).any(test) && accepts(node.value) }
                .take(MAX_COMPLETIONS_EVERYWHERE).toList()
        )
        val found = matching { it.startsWith(wanted) }.ifEmpty { matching { wanted in it } }
        val fromWorkspace = if (current.path.isEmpty()) "" else "/"
        return found.map { Candidate(fromWorkspace + it.path.joinToString("/"), if (childrenOf(it.value) != null) "/" else " ") }
    }

    private fun walk(start: Node, segments: List<String>, lookup: Lookup = Lookup()): List<Node> =
        segments.foldIndexed(listOf(start)) { i, nodes, segment ->
            val afterAnyDepth = segments.getOrNull(i - 1) == "**"
            nodes.flatMap { step(it, segment, lookup, entersMembers = !afterAnyDepth) }
        }

    /** @param entersMembers whether [segment] can name something that a property of [node] holds (see [membersOf]) */
    private fun step(node: Node, segment: String, lookup: Lookup, entersMembers: Boolean): List<Node> {
        if (segment == ".") return listOf(node)
        if (segment == "..") return walk(root, node.path.dropLast(1), lookup)
        if (segment == "**") return listOf(node) + descendants(node, lookup)
        val children = lookup.contentsOf(node.value).orEmpty()
        if (isPattern(segment)) {
            val pattern = globToRegex(segment)
            return children.filterKeys { pattern.matches(it) }.map { (name, child) -> Node(node.path + name, child) }
        }
        findChildName(children, segment)?.let { return listOf(Node(node.path + it, children.getValue(it))) }
        if (!entersMembers) return emptyList()
        lookup.tick()
        val (name, member) = editableMember(propertyOwner(node.value), segment) ?: return emptyList()
        return listOf(Node(node.path + name, member, holder = node))
    }

    /** Prefers an exact match, then a match ignoring case, then a label. */
    private fun findChildName(children: Map<String, Any>, segment: String): String? =
        segment.takeIf { it in children }
            ?: children.keys.filter { it.equals(segment, ignoreCase = true) }.singleOrNull()
            ?: children.filterValues { (it as? NetworkModel)?.label.equals(segment, ignoreCase = true) }.keys.singleOrNull()
}

/**
 * The names a partly typed word could be completed to: those that start with it, or failing that those that start
 * with it ignoring punctuation, as Neuron_1 does for neuron1, or failing that those that contain it.
 */
fun looseMatches(names: Collection<String>, typed: String): List<String> {
    val starting = names.filter { it.startsWith(typed, ignoreCase = true) }
    val wanted = normalized(typed)
    if (starting.isNotEmpty() || wanted.isEmpty()) return starting
    return names.filter { normalized(it).startsWith(wanted) }.ifEmpty { names.filter { wanted in normalized(it) } }
}

/**
 * What one resolution of a path shares across the names the path stands for, so that a range such as `{1..1000}` reads
 * the contents of each object once instead of once per name.
 *
 * @param tick called for each object visited and each name tried
 */
private class Lookup(val tick: () -> Unit = {}) {

    private val contents = IdentityHashMap<Any, Map<String, Any>?>()

    private var names: NameIndex? = null

    fun contentsOf(value: Any): Map<String, Any>? =
        if (contents.containsKey(value)) contents[value] else childrenOf(value).also { contents[value] = it }

    /** The nodes among [everything] that [segment] names, in the order they were found. */
    fun everythingNamed(segment: String, everything: () -> Sequence<Node>): List<Node> =
        (names ?: NameIndex(everything()).also { names = it }).matching(segment)
}

/** Nodes by the names they can be found under: their name or their label, ignoring case. */
private class NameIndex(nodes: Sequence<Node>) {

    private val position = IdentityHashMap<Node, Int>()
    private val byName = HashMap<String, MutableList<Node>>()
    private val byLabel = HashMap<String, MutableList<Node>>()

    init {
        for (node in nodes) {
            position[node] = position.size
            byName.getOrPut(node.name.lowercase()) { mutableListOf() } += node
            (node.value as? NetworkModel)?.label?.let { label -> byLabel.getOrPut(label.lowercase()) { mutableListOf() } += node }
        }
    }

    fun matching(segment: String): List<Node> {
        val lowercase = segment.lowercase()
        return (byName[lowercase].orEmpty() + byLabel[lowercase].orEmpty()).distinct().sortedBy { position.getValue(it) }
    }
}

/** The `where` condition of the running command. */
private class WhereCondition(val expression: Expression) : AbstractCoroutineContextElement(WhereCondition) {
    companion object Key : CoroutineContext.Key<WhereCondition>
}

/**
 * How far a long command has got, for a progress display.
 *
 * @param total how many items there are, if known
 */
class Progress(val what: String, val done: Int, val total: Int? = null)

private fun isPattern(text: String) = '*' in text || '?' in text

/**
 * One node for each object, the one with the shortest path, in the order they were found. What a property holds counts
 * once for each model, since models can share it, as new synapses do their learning rule.
 */
private fun distinctValues(nodes: List<Node>): List<Node> {
    val best = IdentityHashMap<Any, MutableMap<List<String>, Node>>()
    for (node in nodes) {
        best.getOrPut(node.model) { HashMap(1) }.merge(node.propertyPath, node) { a, b -> if (b.path.size < a.path.size) b else a }
    }
    return nodes.filter { best.getValue(it.model)[it.propertyPath] === it }
}

private val bracePattern = Regex("""\{([^{}]*)}""")
private val rangePattern = Regex("""^(-?\d+)\.\.(-?\d+)$""")

/** Expand `{1..3}` and `{a,b}` into each of their values, as a shell does. */
fun expandBraces(text: String): List<String> {
    val match = bracePattern.find(text) ?: return listOf(text)
    val inside = match.groupValues[1]
    val range = rangePattern.find(inside)
    val values = when {
        range != null -> {
            val (from, to) = range.destructured.toList().map { it.toLong() }
            if (abs(to - from) >= MAX_EXPANSION) fail("The range {$inside} is too large.")
            (if (from <= to) from..to else from downTo to).map { it.toString() }
        }
        "," in inside -> inside.split(",")
        else -> return listOf(text)
    }
    val expanded = mutableListOf<String>()
    for (value in values) {
        expanded += expandBraces(text.replaceRange(match.range, value))
        if (expanded.size > MAX_EXPANSION) fail("$text stands for too many names.")
    }
    return expanded
}

/** The canvas of [component], which it has, with its selection and undo history, even while its window is hidden. */
private suspend fun desktopPanel(desktop: SimbrainDesktop?, component: NetworkComponent): NetworkPanel? {
    if (desktop == null) return null
    return (desktop.getDesktopComponent(component) as? NetworkDesktopComponent)?.networkPanel
}

/** What is selected in the network windows that are showing. A selection in a hidden window is one nobody can see. */
private suspend fun desktopSelection(workspace: Workspace, desktop: SimbrainDesktop?): List<NetworkModel> =
    workspace.componentList.filterIsInstance<NetworkComponent>().filter { it.isGuiOn }
        .flatMap { component -> desktopPanel(desktop, component)?.selectionManager?.selectedModels.orEmpty() }

private fun globToRegex(glob: String) = Regex(
    glob.split("*").joinToString(".*") { part -> part.split("?").joinToString(".") { Regex.escape(it) } },
    RegexOption.IGNORE_CASE
)

/** The named contents of a workspace object, in display order, or null if it is not something that has contents. */
fun childrenOf(value: Any): Map<String, Any>? = when (value) {
    is Workspace -> value.componentList.associateBy { it.name }
    is NetworkComponent -> value.network.allModels.named { it.id }
    is WorkspaceComponent -> value.attributeContainers.named { it.id }
    is Subnetwork -> value.modelList.all.named { it.id }
    is NeuronCollection -> value.neuronList.named { it.id }
    is SynapseGroup -> value.synapses.named { it.id }
    else -> null
}

/**
 * The objects held by the properties of a workspace object, such as the update rule of a neuron, by property name. They
 * are separate from its contents ([childrenOf]) so that `**`, `*`, and the search for a bare name pass over them.
 */
fun membersOf(value: Any): Map<String, Any> = editableMembersOf(propertyOwner(value))

/** The object whose properties are shown and set for [value]: for a network component, its network. */
fun propertyOwner(value: Any): Any = (value as? NetworkComponent)?.network ?: value

private fun <T : Any> Iterable<T>.named(name: (T) -> String?): Map<String, Any> =
    mapNotNull { item -> name(item)?.let { it to item } }.toMap(linkedMapOf())

/** Puts a word in quotes if it needs them to be read back as one word. */
fun quoted(word: String) = if (word.any { it.isWhitespace() }) "\"$word\"" else word

/**
 * @param tokens the words of the line, with quotes removed
 * @param tokenStarts where each word begins in the line
 * @param lastTokenStart where the last word begins, or null if the line does not end in a word
 * @param pipes for each `|` outside quotes, how many words came before it
 * @param pipeOffsets where each of those is in the line
 * @param end where the line stops being read: at a comment, or its end
 */
private class ScannedLine(
    val tokens: List<String>,
    val tokenStarts: List<Int>,
    val lastTokenStart: Int?,
    val unterminatedQuote: Boolean,
    val pipes: List<Int>,
    val pipeOffsets: List<Int>,
    val end: Int
)

private fun scan(line: String): ScannedLine {
    val tokens = mutableListOf<String>()
    val tokenStarts = mutableListOf<Int>()
    val pipes = mutableListOf<Int>()
    val pipeOffsets = mutableListOf<Int>()
    val word = StringBuilder()
    var wordStart: Int? = null
    var quote: Char? = null
    var end = line.length

    fun endWord() {
        wordStart?.let { start ->
            tokens += word.toString()
            tokenStarts += start
            word.clear()
            wordStart = null
        }
    }

    for ((index, char) in line.withIndex()) {
        when {
            quote != null -> if (char == quote) quote = null else word.append(char)
            char == '#' && wordStart == null -> {
                end = index
                break
            }
            char.isWhitespace() -> endWord()
            char == '|' -> {
                endWord()
                pipes += tokens.size
                pipeOffsets += index
            }
            else -> {
                if (wordStart == null) wordStart = index
                if (char == '"' || char == '\'') quote = char else word.append(char)
            }
        }
    }
    val lastStart = wordStart
    endWord()
    return ScannedLine(tokens, tokenStarts, lastStart, quote != null, pipes, pipeOffsets, end)
}

/**
 * @param words the words of the command
 * @param filter the text given to `| grep`, if any
 * @param line the line as it was entered
 * @param wordStarts where each word begins in [line]
 * @param end where the command stops in [line]: at a pipe, a comment, or the end
 */
private class ParsedLine(
    val words: List<String>,
    val filter: String?,
    private val line: String,
    private val wordStarts: List<Int>,
    private val end: Int
) {

    /**
     * The condition that follows the word at [whereAt], as it was entered, so that quotes around a value reach the
     * expression parser. A condition given as one quoted word is taken without its quotes.
     */
    fun conditionAfter(whereAt: Int): String {
        val start = wordStarts.getOrNull(whereAt + 1) ?: return ""
        val entered = line.substring(start, end).trim()
        val quote = entered.first()
        val oneQuotedWord = words.size == whereAt + 2 && (quote == '"' || quote == '\'') &&
                entered.last() == quote && entered.count { it == quote } == 2
        return if (oneQuotedWord) words.last() else entered
    }
}

private fun parseLine(line: String): ParsedLine {
    val scanned = scan(line)
    if (scanned.unterminatedQuote) fail("Unterminated quote.")
    val pipe = scanned.pipes.firstOrNull()
        ?: return ParsedLine(scanned.tokens, null, line, scanned.tokenStarts, scanned.end)
    val piped = scanned.tokens.drop(pipe)
    if (scanned.pipes.size > 1 || piped.size < 2 || piped.first() != "grep") fail("The only pipe is | grep <text>.")
    return ParsedLine(scanned.tokens.take(pipe), piped.drop(1).joinToString(" "), line, scanned.tokenStarts, scanned.pipeOffsets.first())
}

/** Split a line into words, respecting quotes and dropping a `#` comment. */
fun tokenize(line: String): List<String> = parseLine(line).words
