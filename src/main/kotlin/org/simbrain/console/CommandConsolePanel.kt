/**
 * A terminal for a [CommandShell]: one scrolling text pane holding the transcript, then the prompt, then what is being
 * typed. Everything before the input is read-only, and output from a command that finishes later is inserted above the
 * prompt, so it never lands in the middle of what is being typed. Commands run off the event thread. Lines pasted
 * together run one after another until one fails, and the rest are then listed instead of run. Lines entered go into a
 * [CommandHistory], which the up arrow steps back through and Ctrl+R searches. A line that starts with `!` refers to
 * one of them (see [CommandHistory.expand]): that line is what runs, is shown and is recorded, and Tab puts it in the
 * input without running it. Cmd+F, or Ctrl+F off the Mac, opens a [FindBar] over the transcript.
 */
package org.simbrain.console

import com.formdev.flatlaf.FlatLaf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.simbrain.util.Theme
import org.simbrain.util.Utils
import org.simbrain.util.swingDispatcher
import org.simbrain.util.swingInvokeLater
import org.simbrain.util.widgets.FindBar
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.gui.SimbrainDesktop
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Font
import java.awt.Insets
import java.awt.datatransfer.DataFlavor
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextPane
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.AncestorEvent
import javax.swing.event.AncestorListener
import javax.swing.text.AbstractDocument
import javax.swing.text.AttributeSet
import javax.swing.text.DefaultEditorKit
import javax.swing.text.DocumentFilter
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import kotlin.math.roundToInt

private const val MAX_TRANSCRIPT_LINES = 5000
private const val STATUS_DELAY_MS = 500L
private const val STATUS_INTERVAL_MS = 100L
private const val BAR_WIDTH = 20
private const val MAX_NOT_RUN_SHOWN = 10

/** The status line for a running command: a bar if its size is known, otherwise a count. */
internal fun statusText(progress: Progress?): String {
    val hint = "Ctrl+C or Esc to cancel."
    progress ?: return "Working. $hint"
    val total = progress.total
    if (total == null || total <= 0) return "${progress.what}: ${"%,d".format(progress.done)} objects. $hint"
    val fraction = (progress.done.toDouble() / total).coerceIn(0.0, 1.0)
    val filled = (fraction * BAR_WIDTH).roundToInt()
    val bar = "[" + "#".repeat(filled) + ".".repeat(BAR_WIDTH - filled) + "]"
    return "$bar ${(fraction * 100).roundToInt()}% ${progress.what} ${"%,d".format(progress.done)} of ${"%,d".format(total)}. $hint"
}

/** What is shown after a pasted line fails, for the lines pasted after it. */
internal fun notRunText(lines: List<String>): String {
    val count = if (lines.size == 1) "1 pasted line was" else "${lines.size} pasted lines were"
    val shown = lines.take(MAX_NOT_RUN_SHOWN).joinToString("\n") { "  $it" }
    val more = if (lines.size > MAX_NOT_RUN_SHOWN) "\n  ... and ${lines.size - MAX_NOT_RUN_SHOWN} more" else ""
    return "Stopped here. $count not run:\n$shown$more"
}

/**
 * @param relayToTerminal for a panel in a Console window, which closes when the workspace is replaced: where to send
 * commands that replace the workspace
 * @param history the lines entered, which by default are kept for this panel only and not saved
 */
class CommandConsolePanel(
    workspace: Workspace,
    desktop: SimbrainDesktop? = null,
    relayToTerminal: ((String) -> Unit)? = null,
    private val history: CommandHistory = CommandHistory()
) : JPanel(BorderLayout()) {

    private val shell = CommandShell(workspace, desktop).apply {
        this.relayToTerminal = relayToTerminal
        this.history = this@CommandConsolePanel.history
        onClearScreen = { swingInvokeLater { clearTranscript() } }
    }

    private val commandScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** Commands waiting to run. Each runs to the end before the next starts, so their output never interleaves. */
    private val queue = Channel<QueuedLine>(Channel.UNLIMITED)

    private val plain = SimpleAttributeSet().apply {
        StyleConstants.setFontFamily(this, Font.MONOSPACED)
        StyleConstants.setFontSize(this, Theme.body.size)
    }

    private val bold = SimpleAttributeSet(plain).apply { StyleConstants.setBold(this, true) }

    internal val textPane = ConsoleTextPane().apply {
        margin = Insets(4, 6, 4, 6)
        // Lets the tab key reach its binding
        focusTraversalKeysEnabled = false
    }

    private val document = textPane.styledDocument as AbstractDocument

    /** The document is the transcript, then a status line while a long command runs, then the prompt, then the input. */
    private var statusStart = 0

    private var promptStart = 0

    private var inputStart = 0

    /** Searches the transcript, and not the status line, prompt or input, which change too often to hold a match. */
    internal val findBar = FindBar(textPane) { document.getText(0, statusStart) }

    @Volatile
    private var runningJob: Job? = null

    /** True while the panel itself is changing the document, which the read-only protection does not apply to. */
    private var editing = false

    /** Where the up and down arrows are in the history, or null when at the line being typed. */
    private var historyIndex: Int? = null

    /** What was being typed when the arrows left it for the history, which going back down past the newest restores. */
    private var draft = ""

    /** The Ctrl+R search under way, if there is one. */
    private var search: HistorySearch? = null

    init {
        add(JScrollPane(textPane).apply { border = BorderFactory.createEmptyBorder() }, BorderLayout.CENTER)
        add(findBar, BorderLayout.NORTH)
        findBar.bindOpenShortcut(this)
        document.documentFilter = InputFilter()
        writePrompt()
        insertOutput(
            "Enter ${bold("help")} for a list, ${bold("examples")} for some to copy and paste, " +
                    "or ${bold("tour")} for a step-by-step walkthrough."
        )
        commandScope.launch { runQueue() }

        bindKey("ENTER", "console-enter") { enterLine() }
        bindKey("UP", "console-previous") { moveThroughHistory(-1) }
        bindKey("DOWN", "console-next") { moveThroughHistory(1) }
        bindKey("TAB", "console-complete") { completeInput() }
        bindKey("ESCAPE", "console-cancel") {
            when {
                search != null -> endSearch(keepMatch = false)
                findBar.isOpen -> findBar.close()
                else -> cancelRunning()
            }
        }
        bindKey("ctrl C", "console-interrupt") { interrupt() }
        bindKey("ctrl R", "console-search") { searchHistory() }
        val deletePrevious = textPane.actionMap.get(DefaultEditorKit.deletePrevCharAction)
        bindKey("BACK_SPACE", "console-backspace") {
            val current = search
            if (current == null) {
                caretToInputIfAbove()
                deletePrevious.actionPerformed(ActionEvent(textPane, ActionEvent.ACTION_PERFORMED, ""))
            } else {
                setSearchQuery(current.query.dropLast(1))
            }
        }
        bindKey("HOME", "console-home") { textPane.caretPosition = inputStart }
        bindKey("meta LEFT", "console-home") { textPane.caretPosition = inputStart }
        bindKey("ctrl U", "console-delete-to-start") { deleteToInputStart() }
        if (Utils.isMacOSX()) bindKey("meta BACK_SPACE", "console-delete-to-start") { deleteToInputStart() }

        // Moving the caret off the end of the line a search found takes that line as the input, to be edited
        textPane.addCaretListener { event ->
            if (!editing && event.dot != document.length) acceptSearchLater()
        }

        textPane.addAncestorListener(object : AncestorListener {
            override fun ancestorAdded(event: AncestorEvent) {
                textPane.requestFocusInWindow()
            }

            override fun ancestorRemoved(event: AncestorEvent) {}

            override fun ancestorMoved(event: AncestorEvent) {}
        })
    }

    /** Run [line] as though it had been entered. The job finishes once its output is in the transcript. */
    fun submit(line: String): Job = submit(QueuedLine(line))

    private fun submit(queued: QueuedLine): Job {
        if (shell.isImmediate(queued.line)) {
            commandScope.launch { runAndShow(queued) }
        } else {
            queue.trySend(queued)
        }
        return queued.done
    }

    /** Stop running commands. Called when the console is closed. */
    fun close() {
        queue.close()
        commandScope.cancel()
    }

    private suspend fun runQueue() = coroutineScope {
        for (queued in queue) {
            if (queued.batch?.stopped == true) {
                queued.done.complete()
                continue
            }
            shell.progress = null
            val job = launch { runAndShow(queued, showsProgress = true) }
            runningJob = job
            job.join()
            runningJob = null
        }
    }

    /**
     * Copy if text is selected, as Ctrl+C does on Windows, otherwise leave a history search, cancel what is running or
     * discard the input.
     */
    private fun interrupt() {
        when {
            !textPane.selectedText.isNullOrEmpty() -> textPane.copy()
            search != null -> endSearch(keepMatch = false)
            runningJob != null -> cancelRunning()
            else -> {
                replaceInput("")
                historyIndex = null
            }
        }
    }

    /** Cancel the running command and drop any waiting to run. */
    private fun cancelRunning() {
        val job = runningJob ?: return
        var dropped = 0
        while (true) {
            val waiting = queue.tryReceive().getOrNull() ?: break
            waiting.done.complete()
            dropped++
        }
        job.cancel()
        if (dropped > 0) insertOutput("Dropped $dropped waiting command(s).")
    }

    /**
     * Shows the line after the prompt, runs it, and shows its output.
     *
     * @param showsProgress whether to show a status line if the command takes a while
     */
    private suspend fun runAndShow(queued: QueuedLine, showsProgress: Boolean = false) = coroutineScope {
        val status = if (showsProgress) launch { showStatusWhileRunning() } else null
        try {
            withContext(swingDispatcher) { insertOutput(shell.prompt, queued.line) }
            val outcome = queued.problem?.let { Outcome(it, failed = true) } ?: shell.outcomeOf(queued.line)
            status?.cancelAndJoin()
            val notRun = if (outcome.failed) stopBatchAt(queued) else emptyList()
            withContext(swingDispatcher) {
                setStatus(null)
                if (outcome.text.isNotEmpty()) insertOutput(outcome.text)
                if (notRun.isNotEmpty()) insertOutput(notRunText(notRun))
                refreshPrompt()
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable + swingDispatcher) {
                setStatus(null)
                insertOutput(cancelledText())
                refreshPrompt()
            }
            throw e
        } finally {
            queued.done.complete()
        }
    }

    /**
     * Keep the lines pasted after a line that failed from running, since they are likely to depend on it. Returns
     * those lines.
     */
    private fun stopBatchAt(queued: QueuedLine): List<String> {
        val batch = queued.batch ?: return emptyList()
        batch.stopped = true
        return batch.lines.drop(queued.indexInBatch + 1).filterNot(shell::isImmediate)
    }

    private fun cancelledText() =
        if (shell.progress?.what == "Searching") {
            "Cancelled. A longer path, such as net1/Neuron_1, searches less."
        } else {
            "Cancelled."
        }

    private suspend fun showStatusWhileRunning() {
        delay(STATUS_DELAY_MS)
        while (true) {
            val text = statusText(shell.progress)
            withContext(swingDispatcher) { setStatus(text) }
            delay(STATUS_INTERVAL_MS)
        }
    }

    private fun bindKey(key: String, name: String, action: () -> Unit) {
        textPane.inputMap.put(KeyStroke.getKeyStroke(key), name)
        textPane.actionMap.put(name, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = action()
        })
    }

    private fun enterLine() {
        endSearch(keepMatch = true)
        val (line, problem) = recall(currentInput())
        replaceInput("")
        historyIndex = null
        submit(QueuedLine(line, problem = problem))
    }

    /**
     * What to run for a line as it was entered, which for one that starts with `!` is the earlier line it refers to.
     * That is what goes in the history. A line that refers to nothing there is not recorded, and comes back as it is
     * with the problem to show in place of running it.
     */
    private fun recall(entered: String): Pair<String, String?> = try {
        history.expand(entered).also(history::add) to null
    } catch (e: CommandException) {
        entered to e.message
    }

    /** Ctrl+U in a shell: deletes the input before the caret, or the selection if there is one. */
    private fun deleteToInputStart() {
        if (textPane.selectionStart != textPane.selectionEnd) {
            textPane.replaceSelection("")
            return
        }
        caretToInputIfAbove()
        val caret = textPane.caretPosition
        if (caret > inputStart) document.remove(inputStart, caret - inputStart)
    }

    /**
     * Before a key that deletes input: a caret left in the transcript, by a click or by the find bar, goes to the end
     * of the input, where typing with it up there goes too.
     */
    private fun caretToInputIfAbove() {
        if (textPane.selectionStart == textPane.selectionEnd && textPane.caretPosition < inputStart) {
            textPane.caretPosition = document.length
        }
    }

    private fun moveThroughHistory(step: Int) {
        if (search != null) return stepSearch(step)
        if (historyIndex == null) draft = currentInput()
        val index = ((historyIndex ?: history.size) + step).coerceIn(0, history.size)
        historyIndex = index.takeIf { it < history.size }
        replaceInput(history.getOrNull(index) ?: draft)
    }

    /** Start a search back through the history, or go to the next older match of the one under way. */
    private fun searchHistory() {
        if (search != null) return stepSearch(-1)
        textPane.caretPosition = document.length
        search = HistorySearch(currentInput())
        showSearch()
    }

    /** Go to the next match that reads differently from the one shown: an older one, or a newer one if [step] is 1. */
    private fun stepSearch(step: Int) {
        val current = search ?: return
        val shown = current.match?.let(history::getOrNull)
        val found = history.search(current.query, (current.match ?: history.size) + step, step, except = shown)
        if (found != null) current.match = found
        current.failed = found == null
        showSearch()
    }

    /** A longer query keeps the match shown if it still fits, and a shorter one starts again from the newest line. */
    private fun setSearchQuery(query: String) {
        val current = search ?: return
        val from = if (query.startsWith(current.query)) current.match ?: (history.size - 1) else history.size - 1
        val found = if (query.isEmpty()) null else history.search(query, from)
        current.query = query
        if (found != null || query.isEmpty()) current.match = found
        current.failed = found == null && query.isNotEmpty()
        showSearch()
    }

    private fun showSearch() {
        val current = search ?: return
        refreshPrompt()
        replaceInput(current.match?.let(history::getOrNull) ?: current.savedInput)
    }

    /** Leave a search, with the line it found as the input, or what was typed before it if [keepMatch] is false. */
    private fun endSearch(keepMatch: Boolean) {
        val current = search ?: return
        search = null
        refreshPrompt()
        val match = current.match
        if (!keepMatch) {
            replaceInput(current.savedInput)
        } else if (match != null) {
            historyIndex = match
            draft = current.savedInput
        }
    }

    /**
     * Take the line a search found as the input, once the caret move or edit that calls for it is over. The document
     * can't be changed in the middle of either.
     */
    private fun acceptSearchLater() {
        if (search != null) SwingUtilities.invokeLater { endSearch(keepMatch = true) }
    }

    /** The shell's prompt, or during a history search, what is being searched for. */
    private fun promptText(): String {
        val current = search ?: return shell.prompt
        return "(${if (current.failed) "failed " else ""}reverse-i-search)'${current.query}': "
    }

    private fun completeInput() {
        if (search != null) return endSearch(keepMatch = true)
        val input = currentInput()
        val recalled = try {
            history.expand(input)
        } catch (e: CommandException) {
            return insertOutput(e.message.orEmpty())
        }
        if (recalled != input) return replaceInput(recalled)
        val completion = shell.complete(input)
        replaceInput(completion.line)
        if (completion.options.isNotEmpty()) insertOutput(completion.options.joinToString("  ") { quoted(it) })
    }

    /**
     * Multiple lines run one after another, as in a terminal, and text after the last line break stays as input. They
     * end a history search without taking the line it found, so that only what was pasted runs.
     */
    internal fun pasteText(text: String) {
        val lines = text.lines()
        if (lines.size > 1) endSearch(keepMatch = false)
        if (lines.size == 1) {
            if (textPane.caretPosition < inputStart) textPane.caretPosition = document.length
            textPane.replaceSelection(text)
            return
        }
        val complete = (listOf(currentInput() + lines.first()) + lines.subList(1, lines.size - 1)).filter { it.isNotBlank() }
        replaceInput(lines.last())
        historyIndex = null
        val recalled = complete.map(::recall)
        val batch = Batch(recalled.map { it.first })
        recalled.forEachIndexed { index, (line, problem) -> submit(QueuedLine(line, batch, index, problem)) }
    }

    private fun currentInput() = document.getText(inputStart, document.length - inputStart)

    private inline fun edit(block: () -> Unit) {
        editing = true
        try {
            block()
        } finally {
            editing = false
        }
    }

    private fun replaceInput(text: String) {
        edit { document.replace(inputStart, document.length - inputStart, text, bold) }
        textPane.caretPosition = document.length
    }

    private fun writePrompt() {
        statusStart = document.length
        promptStart = document.length
        edit { document.insertString(promptStart, shell.prompt, plain) }
        inputStart = document.length
        textPane.caretPosition = inputStart
    }

    /**
     * Add a line to the transcript, above the prompt. Parts of [text] marked with [org.simbrain.console.bold] are bold,
     * and so is [boldText], which follows it, as for a command after its prompt.
     */
    internal fun insertOutput(text: String, boldText: String = "") {
        val segments = styledSegments(text) + (boldText to true) + ("\n" to false)
        keepingCaretInInput {
            var offset = statusStart
            edit {
                for ((segment, isBold) in segments.filter { it.first.isNotEmpty() }) {
                    document.insertString(offset, segment, if (isBold) bold else plain)
                    offset += segment.length
                }
            }
            shiftFromStatus(offset - statusStart)
            trimTranscript()
        }
        findBar.refresh()
        scrollToInput()
    }

    private fun shiftFromStatus(added: Int) {
        statusStart += added
        promptStart += added
        inputStart += added
    }

    /** Show [text] on the line above the prompt, or remove that line if null. */
    private fun setStatus(text: String?) {
        val line = text?.let { it + "\n" } ?: ""
        val oldLength = promptStart - statusStart
        if (document.getText(statusStart, oldLength) == line) return
        keepingCaretInInput {
            edit { document.replace(statusStart, oldLength, line, plain) }
            promptStart += line.length - oldLength
            inputStart += line.length - oldLength
        }
        scrollToInput()
    }

    private fun refreshPrompt() {
        val prompt = promptText()
        if (document.getText(promptStart, inputStart - promptStart) == prompt) return
        keepingCaretInInput {
            edit { document.replace(promptStart, inputStart - promptStart, prompt, plain) }
            inputStart = promptStart + prompt.length
        }
    }

    /** Runs a change to the text above the input, then puts the caret and any selection back if they were in the input. */
    private inline fun keepingCaretInInput(change: () -> Unit) {
        val caretInInput = textPane.caret.dot - inputStart
        val markInInput = textPane.caret.mark - inputStart
        change()
        if (caretInInput < 0) return
        textPane.caretPosition = inputStart + if (markInInput >= 0) markInInput else caretInInput
        if (markInInput >= 0) textPane.moveCaretPosition(inputStart + caretInInput)
    }

    private fun trimTranscript() {
        val root = document.defaultRootElement
        val excess = root.elementCount - MAX_TRANSCRIPT_LINES
        if (excess <= 0) return
        val end = root.getElement(excess).startOffset
        if (end > statusStart) return
        edit { document.remove(0, end) }
        shiftFromStatus(-end)
    }

    private fun clearTranscript() {
        keepingCaretInInput {
            val removed = statusStart
            edit { document.remove(0, removed) }
            shiftFromStatus(-removed)
        }
        findBar.refresh()
    }

    /** Not while the find bar is open, when the view is on a match that new output shouldn't scroll away from. */
    private fun scrollToInput() {
        if (findBar.isOpen) return
        SwingUtilities.invokeLater {
            textPane.modelToView2D(document.length)?.bounds?.let(textPane::scrollRectToVisible)
        }
    }

    /**
     * @param savedInput what was being typed when the search began
     */
    private class HistorySearch(val savedInput: String) {
        var query = ""

        /** The index in the history of the line shown, or null before anything has matched. */
        var match: Int? = null

        /** True when nothing further matches, and the line shown is the last that did. */
        var failed = false
    }

    /** Lines pasted together. Once one of them fails, those after it are not run. */
    private class Batch(val lines: List<String>) {
        @Volatile
        var stopped = false
    }

    /**
     * @param batch what the line was pasted with, if it was pasted, and [indexInBatch] its place there
     * @param problem what to show in place of running the line, for one that refers to a line the history lacks
     */
    private class QueuedLine(
        val line: String,
        val batch: Batch? = null,
        val indexInBatch: Int = 0,
        val problem: String? = null
    ) {
        val done: CompletableJob = Job()
    }

    /** Black on white or white on black, following the theme. */
    internal inner class ConsoleTextPane : JTextPane() {

        override fun updateUI() {
            super.updateUI()
            val dark = FlatLaf.isLafDark()
            background = if (dark) Color.BLACK else Color.WHITE
            foreground = if (dark) Color.WHITE else Color.BLACK
            caretColor = foreground
        }

        /** What is typed during a history search adds to what is searched for. */
        override fun replaceSelection(content: String?) {
            val current = search
            if (current == null) super.replaceSelection(content) else setSearchQuery(current.query + content.orEmpty())
        }

        override fun paste() {
            val text = runCatching { toolkit.systemClipboard.getData(DataFlavor.stringFlavor) as String }.getOrNull()
            if (text != null) pasteText(text)
        }
    }

    /**
     * Protects what is above the input. Typing with the caret up there goes to the end of the input instead. An edit to
     * the line a history search found takes that line as the input.
     */
    private inner class InputFilter : DocumentFilter() {

        override fun insertString(fb: FilterBypass, offset: Int, text: String?, attrs: AttributeSet?) =
            replace(fb, offset, 0, text, attrs)

        override fun remove(fb: FilterBypass, offset: Int, length: Int) {
            if (editing || offset >= inputStart) super.remove(fb, offset, length)
            if (!editing) acceptSearchLater()
        }

        override fun replace(fb: FilterBypass, offset: Int, length: Int, text: String?, attrs: AttributeSet?) {
            when {
                editing -> super.replace(fb, offset, length, text, attrs)
                offset >= inputStart -> super.replace(fb, offset, length, text, bold)
                else -> {
                    super.insertString(fb, document.length, text.orEmpty(), bold)
                    textPane.caretPosition = document.length
                }
            }
            if (!editing) acceptSearchLater()
        }
    }
}
