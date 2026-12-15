package org.simbrain.console

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.simbrain.network.NetworkComponent
import org.simbrain.workspace.Workspace
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.io.File
import javax.swing.SwingUtilities
import javax.swing.TransferHandler
import javax.swing.text.StyleConstants

class CommandConsolePanelTest {

    private fun panel(
        workspace: Workspace = Workspace().apply { addWorkspaceComponent(NetworkComponent("net1")) },
        history: CommandHistory = CommandHistory()
    ): CommandConsolePanel {
        lateinit var panel: CommandConsolePanel
        SwingUtilities.invokeAndWait { panel = CommandConsolePanel(workspace, history = history) }
        return panel
    }

    private fun <T> onEdt(block: () -> T): T {
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private val CommandConsolePanel.text: String
        get() = onEdt { textPane.document.getText(0, textPane.document.length) }

    private fun CommandConsolePanel.type(text: String) = onEdt { textPane.replaceSelection(text) }

    private fun CommandConsolePanel.press(action: String) =
        onEdt { textPane.actionMap.get(action).actionPerformed(null) }

    private fun CommandConsolePanel.awaitText(expected: String) = runBlocking {
        withTimeoutOrNull(30_000) {
            while (expected !in text) delay(5)
        } ?: fail("Timed out waiting for \"$expected\" in:\n$text")
    }

    private fun CommandConsolePanel.enter(line: String, expected: String) {
        type(line)
        press("console-enter")
        awaitText(expected)
    }

    @Test
    fun `a typed command shows its output above a new prompt`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        assertTrue(panel.text.endsWith("> ls\nnet1\n> "), panel.text)
    }

    @Test
    fun `the prompt follows cd`() {
        val panel = panel()
        panel.type("cd net1")
        panel.press("console-enter")
        panel.awaitText("net1> ")
        assertTrue(panel.text.endsWith("net1> "), panel.text)
    }

    @Test
    fun `text above the input can't be deleted`() {
        val panel = panel()
        val before = panel.text
        onEdt { panel.textPane.document.remove(0, 5) }
        assertEquals(before, panel.text)
    }

    @Test
    fun `backspace stops at the prompt`() {
        val panel = panel()
        val before = panel.text
        onEdt { panel.textPane.document.remove(before.length - 1, 1) }
        assertEquals(before, panel.text)
    }

    @Test
    fun `the input can be edited`() {
        val panel = panel()
        panel.type("lss")
        onEdt { panel.textPane.document.remove(panel.textPane.document.length - 1, 1) }
        assertTrue(panel.text.endsWith("> ls"), panel.text)
    }

    @Test
    fun `typing with the caret in the transcript goes to the input`() {
        val panel = panel()
        val before = panel.text
        onEdt { panel.textPane.caretPosition = 2 }
        panel.type("ls")
        assertEquals(before + "ls", panel.text)
    }

    @Test
    fun `tab completes the input and leaves the caret at its end`() {
        val panel = panel()
        panel.type("sh")
        panel.press("console-complete")
        assertTrue(panel.text.endsWith("> show "), panel.text)
        assertEquals(0, onEdt { panel.textPane.document.length - panel.textPane.caretPosition })
    }

    @Test
    fun `output arriving while typing goes above the input and keeps the caret in place`() {
        val panel = panel()
        panel.type("partial")
        onEdt { panel.textPane.caretPosition = panel.textPane.document.length - 3 }
        val fromEnd = onEdt { panel.textPane.document.length - panel.textPane.caretPosition }
        onEdt { panel.insertOutput("late output") }
        assertTrue(panel.text.endsWith("late output\n> partial"), panel.text)
        assertEquals(fromEnd, onEdt { panel.textPane.document.length - panel.textPane.caretPosition })
    }

    @Test
    fun `tab with several matches lists them above the input`() {
        val panel = panel()
        panel.type("s")
        panel.press("console-complete")
        val text = panel.text
        assertTrue("show" in text && "stop" in text && "set" in text, text)
        assertTrue(text.endsWith("> s"), text)
    }

    @Test
    fun `up and down move through history`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.enter("help ls", "List contents")
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("> help ls"), panel.text)
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("> ls"), panel.text)
        panel.press("console-next")
        panel.press("console-next")
        assertTrue(panel.text.endsWith("> "), panel.text)
    }

    @Test
    fun `lines entered are recalled by a later panel with the same history file`() {
        val file = File.createTempFile("command_history", ".txt").apply { deleteOnExit() }
        val first = panel(history = CommandHistory(file))
        first.enter("ls", "net1\n")
        first.enter("help ls", "List contents")
        val later = panel(history = CommandHistory(file))
        later.press("console-previous")
        later.press("console-previous")
        assertTrue(later.text.endsWith("> ls"), later.text)
    }

    @Test
    fun `ctrl r shows the newest line containing what is typed, and again shows an older one`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.enter("ls net1", "(empty)")
        panel.enter("help ls", "List contents")
        panel.press("console-search")
        panel.type("NET")
        assertTrue(panel.text.endsWith("(reverse-i-search)'NET': ls net1"), panel.text)
        panel.press("console-backspace")
        panel.press("console-backspace")
        panel.press("console-backspace")
        panel.type("ls")
        assertTrue(panel.text.endsWith("(reverse-i-search)'ls': help ls"), panel.text)
        panel.press("console-search")
        assertTrue(panel.text.endsWith("(reverse-i-search)'ls': ls net1"), panel.text)
        panel.press("console-search")
        assertTrue(panel.text.endsWith("(reverse-i-search)'ls': ls"), panel.text)
        panel.press("console-next")
        assertTrue(panel.text.endsWith("(reverse-i-search)'ls': ls net1"), panel.text)
    }

    @Test
    fun `a search with nothing further to find says so and keeps the line shown`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.press("console-search")
        panel.type("l")
        panel.type("x")
        assertTrue(panel.text.endsWith("(failed reverse-i-search)'lx': ls"), panel.text)
        panel.press("console-backspace")
        assertTrue(panel.text.endsWith("(reverse-i-search)'l': ls"), panel.text)
        panel.press("console-search")
        assertTrue(panel.text.endsWith("(failed reverse-i-search)'l': ls"), panel.text)
    }

    @Test
    fun `enter runs the line a search found`() {
        val panel = panel()
        panel.enter("ls net1", "(empty)")
        panel.enter("ls", "net1\n")
        panel.press("console-search")
        panel.type("net")
        panel.press("console-enter")
        panel.awaitText("> ls\nnet1\n> ls net1\n(empty)\n> ")
    }

    @Test
    fun `escape and ctrl c leave a search with what was being typed`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.type("add neu")
        panel.press("console-search")
        panel.type("ls")
        assertTrue(panel.text.endsWith("(reverse-i-search)'ls': ls"), panel.text)
        panel.press("console-cancel")
        assertTrue(panel.text.endsWith("\n> add neu"), panel.text)
        panel.press("console-search")
        panel.type("ls")
        panel.press("console-interrupt")
        assertTrue(panel.text.endsWith("\n> add neu"), panel.text)
        panel.type("rons")
        assertTrue(panel.text.endsWith("\n> add neurons"), panel.text)
    }

    @Test
    fun `moving the caret or pressing tab takes the line a search found as the input`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.enter("help ls", "List contents")
        panel.press("console-search")
        panel.type("hel")
        panel.press("console-home")
        assertTrue(panel.text.endsWith("\n> help ls"), panel.text)
        panel.type("x")
        assertTrue(panel.text.endsWith("\n> xhelp ls"), panel.text)
        panel.press("console-interrupt")
        panel.press("console-search")
        panel.type("hel")
        panel.press("console-complete")
        assertTrue(panel.text.endsWith("\n> help ls"), panel.text)
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("\n> ls"), panel.text)
    }

    @Test
    fun `output arriving during a search leaves the search in place`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.press("console-search")
        panel.type("l")
        onEdt { panel.insertOutput("late output") }
        assertTrue(panel.text.endsWith("late output\n(reverse-i-search)'l': ls"), panel.text)
        panel.type("s")
        assertTrue(panel.text.endsWith("(reverse-i-search)'ls': ls"), panel.text)
    }

    @Test
    fun `lines pasted during a search run as pasted, without the line the search found`() {
        val panel = panel()
        panel.enter("help ls", "List contents")
        panel.press("console-search")
        panel.type("hel")
        onEdt { panel.pasteText("ls net1\n") }
        panel.awaitText("> ls net1\n(empty)\n> ")
        assertFalse("help lsls" in panel.text, panel.text)
    }

    @Test
    fun `editing the line a search found takes it as the input`() {
        val panel = panel()
        panel.enter("help ls", "List contents")
        panel.press("console-search")
        panel.type("hel")
        onEdt { panel.textPane.document.remove(panel.textPane.document.length - 1, 1) }
        assertTrue(panel.text.endsWith("\n> help l"), panel.text)
        panel.type("s")
        assertTrue(panel.text.endsWith("\n> help ls"), panel.text)
    }

    @Test
    fun `selecting part of the line a search found keeps the selection`() {
        val panel = panel()
        panel.enter("help ls", "List contents")
        panel.press("console-search")
        panel.type("hel")
        onEdt { panel.textPane.moveCaretPosition(panel.textPane.document.length - 2) }
        assertTrue(panel.text.endsWith("\n> help ls"), panel.text)
        assertEquals("ls", onEdt { panel.textPane.selectedText })
    }

    @Test
    fun `pasted lines that ran are in the history`() {
        val panel = panel()
        onEdt { panel.pasteText("ls\nls net1\n") }
        panel.awaitText("> ls net1\n(empty)")
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("\n> ls net1"), panel.text)
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("\n> ls"), panel.text)
    }

    @Test
    fun `coming back down from the history restores what was being typed`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.type("add neu")
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("\n> ls"), panel.text)
        panel.press("console-next")
        assertTrue(panel.text.endsWith("\n> add neu"), panel.text)
    }

    @Test
    fun `up after ctrl c clears the input starts from the newest line`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.enter("help ls", "List contents")
        panel.press("console-previous")
        panel.press("console-previous")
        panel.press("console-interrupt")
        assertTrue(panel.text.endsWith("\n> "), panel.text)
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("\n> help ls"), panel.text)
    }

    @Test
    fun `backspace outside a search deletes the character before the caret`() {
        val panel = panel()
        panel.type("lss")
        panel.press("console-backspace")
        assertTrue(panel.text.endsWith("> ls"), panel.text)
    }

    @Test
    fun `home goes to the start of the input`() {
        val panel = panel()
        val inputStart = panel.text.length
        panel.type("ls")
        panel.press("console-home")
        assertEquals(inputStart, onEdt { panel.textPane.caretPosition })
    }

    @Test
    fun `commands are bold and output is not`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        val text = panel.text
        fun isBold(offset: Int) = onEdt {
            StyleConstants.isBold(panel.textPane.styledDocument.getCharacterElement(offset).attributes)
        }
        assertTrue(isBold(text.indexOf("> ls") + 2))
        assertFalse(isBold(text.indexOf("> ls")))
        assertFalse(isBold(text.indexOf("net1\n")))
    }

    @Test
    fun `help is bold in the intro`() {
        val panel = panel()
        val text = panel.text
        fun isBold(offset: Int) = onEdt {
            StyleConstants.isBold(panel.textPane.styledDocument.getCharacterElement(offset).attributes)
        }
        assertTrue(isBold(text.indexOf("help")))
        assertFalse(isBold(text.indexOf("Enter")))
    }

    @Test
    fun `pasting one line adds it to the input`() {
        val panel = panel()
        onEdt { panel.pasteText("ls net1") }
        assertTrue(panel.text.endsWith("> ls net1"), panel.text)
    }

    @Test
    fun `pasting several lines runs them in order and keeps the last fragment`() {
        val panel = panel()
        onEdt { panel.pasteText("add neurons 1\nls net1\npartial") }
        panel.awaitText("> ls net1\nNeuron_1")
        val text = panel.text
        assertTrue(text.indexOf("Added Neuron_1") < text.indexOf("> ls net1"), text)
        assertTrue(text.endsWith("> partial"), text)
    }

    @Test
    fun `pasted commands leave what is being typed alone`() {
        val panel = panel()
        onEdt { panel.pasteText("run 20\nls net1\n") }
        panel.type("abc")
        panel.awaitText("> ls net1\n(empty)")
        val text = panel.text
        assertTrue(text.endsWith("> abc"), text)
        assertTrue(text.indexOf("Ran 20") < text.indexOf("> ls net1"), text)
    }

    @Test
    fun `stop runs while another command is running`() {
        val workspace = Workspace().apply { addWorkspaceComponent(NetworkComponent("net1")) }
        val panel = panel(workspace)
        panel.submit("run 100000000")
        runBlocking { withTimeout(30_000) { while (workspace.time < 2) delay(5) } }
        panel.submit("stop")
        panel.awaitText("Ran ")
        assertTrue(panel.text.indexOf("> stop") < panel.text.indexOf("Ran "), panel.text)
    }

    @Test
    fun `a long command shows progress and escape cancels it`() {
        val workspace = Workspace().apply { addWorkspaceComponent(NetworkComponent("net1")) }
        val panel = panel(workspace)
        panel.type("abc")
        panel.submit("run 100000000")
        panel.submit("ls")
        panel.awaitText("Esc to cancel.")
        assertTrue(panel.text.contains("Running"), panel.text)
        panel.press("console-cancel")
        panel.awaitText("Cancelled.")
        val text = panel.text
        assertTrue("Dropped 1 waiting command(s)." in text, text)
        assertFalse("Esc to cancel." in text, text)
        assertTrue(text.endsWith("Cancelled.\n> abc"), text)
        runBlocking { withTimeout(30_000) { while (workspace.updater.isRunning) delay(5) } }
    }

    @Test
    fun `the status line shows a bar when the total is known`() {
        assertEquals(
            "[#####...............] 25% Setting 250 of 1,000. Ctrl+C or Esc to cancel.",
            statusText(Progress("Setting", 250, 1000))
        )
        assertEquals("Searching: 52,000 objects. Ctrl+C or Esc to cancel.", statusText(Progress("Searching", 52_000)))
        assertEquals("Working. Ctrl+C or Esc to cancel.", statusText(null))
    }

    @Test
    fun `examples copied from help can be pasted back to run them`() {
        val panel = panel()
        panel.enter("help ls", "Examples")
        val clipboard = Clipboard("test")
        onEdt {
            val text = panel.textPane.document.getText(0, panel.textPane.document.length)
            val start = text.indexOf("Examples:\n") + "Examples:\n".length
            val end = text.indexOf("ls net1/Neuron_*")
            panel.textPane.select(start, end)
            panel.textPane.transferHandler.exportToClipboard(panel.textPane, clipboard, TransferHandler.COPY)
        }
        val copied = clipboard.getData(DataFlavor.stringFlavor) as String
        assertEquals("ls\nls net1\n", copied)
        onEdt { panel.pasteText(copied) }
        panel.awaitText("> ls net1\n(empty)")
        assertTrue(panel.text.contains("> ls\nnet1\n"), panel.text)
    }

    @Test
    fun `ctrl c cancels a running command, and otherwise clears the input`() {
        val workspace = Workspace().apply { addWorkspaceComponent(NetworkComponent("net1")) }
        val panel = panel(workspace)
        panel.submit("run 100000000")
        panel.awaitText("to cancel.")
        panel.press("console-interrupt")
        panel.awaitText("Cancelled.")
        panel.type("partial")
        panel.press("console-interrupt")
        assertTrue(panel.text.endsWith("> "), panel.text)
        runBlocking { withTimeout(30_000) { while (workspace.updater.isRunning) delay(5) } }
    }

    @Test
    fun `command names in help are bold`() {
        val panel = panel()
        panel.enter("help", "Inspect")
        val offset = panel.text.indexOf("\n  ls") + 3
        assertTrue(onEdt { StyleConstants.isBold(panel.textPane.styledDocument.getCharacterElement(offset).attributes) })
        assertFalse(panel.text.contains('\u0001'))
    }

    @Test
    fun `cls clears the transcript`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.type("cls")
        panel.press("console-enter")
        runBlocking {
            withTimeout(30_000) {
                while (panel.text != "> ") delay(5)
            }
        }
    }

    @Test
    fun `a pasted line that fails keeps the lines after it from running, and lists them`() {
        val panel = panel()
        onEdt { panel.pasteText("add neurons 1\nset net1/Nope x=1\nadd neurons 5\nls net1\n") }
        panel.awaitText("Not found: net1/Nope\nStopped here. 2 pasted lines were not run:\n  add neurons 5\n  ls net1\n")
        panel.enter("ls net1", "> ls net1\nNeuron_1\n")
        assertFalse("Neuron_2" in panel.text, panel.text)
    }

    @Test
    fun `a typed line that fails does not keep later lines from running`() {
        val panel = panel()
        panel.enter("set net1/Nope x=1", "Not found: net1/Nope")
        panel.enter("add neurons 1", "Added Neuron_1.")
        assertFalse("Stopped here" in panel.text, panel.text)
    }

    @Test
    fun `a paste after one that stopped runs normally`() {
        val panel = panel()
        onEdt { panel.pasteText("set net1/Nope x=1\nadd neurons 5\n") }
        panel.awaitText("Stopped here. 1 pasted line was not run:\n  add neurons 5\n")
        onEdt { panel.pasteText("add neurons 1\nls net1\n") }
        panel.awaitText("> ls net1\nNeuron_1\n")
    }

    @Test
    fun `the lines not run are listed up to a limit`() {
        assertEquals("Stopped here. 1 pasted line was not run:\n  ls", notRunText(listOf("ls")))
        val text = notRunText(List(12) { "ls $it" })
        assertTrue(text.startsWith("Stopped here. 12 pasted lines were not run:\n  ls 0\n"), text)
        assertTrue(text.endsWith("  ls 9\n  ... and 2 more"), text)
    }

    @Test
    fun `the find bar counts matches in the transcript and not in the input`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.type("ls net1")
        onEdt {
            panel.findBar.open()
            panel.findBar.field.text = "net1"
        }
        assertEquals("1 / 1", onEdt { panel.findBar.countLabel.text })
    }

    @Test
    fun `output arriving while the find bar is open is searched and leaves the caret in the input`() {
        val panel = panel()
        panel.type("partial")
        onEdt {
            panel.findBar.open()
            panel.findBar.field.text = "late"
        }
        assertEquals("No results", onEdt { panel.findBar.countLabel.text })
        onEdt { panel.insertOutput("late output") }
        onEdt { }
        assertEquals("1 / 1", onEdt { panel.findBar.countLabel.text })
        assertEquals(onEdt { panel.textPane.document.length }, onEdt { panel.textPane.caretPosition })
        panel.type("ly")
        assertTrue(panel.text.endsWith("late output\n> partially"), panel.text)
    }

    @Test
    fun `typing after going to a match goes to the input`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        onEdt {
            panel.findBar.open()
            panel.findBar.field.text = "net1"
        }
        assertTrue(onEdt { panel.textPane.caretPosition } < panel.text.lastIndexOf("> "))
        panel.type("ls")
        assertTrue(panel.text.endsWith("net1\n> ls"), panel.text)
    }

    @Test
    fun `backspace and ctrl u after closing the find bar on a match delete from the end of the input`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.type("ls net1x")
        onEdt {
            panel.findBar.open()
            panel.findBar.field.text = "net1"
            panel.findBar.close()
        }
        assertTrue(onEdt { panel.textPane.caretPosition } < panel.text.lastIndexOf("> "))
        panel.press("console-backspace")
        assertTrue(panel.text.endsWith("net1\n> ls net1"), panel.text)
        onEdt { panel.textPane.caretPosition = 0 }
        panel.press("console-delete-to-start")
        assertTrue(panel.text.endsWith("net1\n> "), panel.text)
    }

    @Test
    fun `clearing the screen clears the matches`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        onEdt {
            panel.findBar.open()
            panel.findBar.field.text = "net1"
        }
        panel.type("cls")
        panel.press("console-enter")
        runBlocking {
            withTimeoutOrNull(30_000) {
                while (onEdt { panel.findBar.countLabel.text } != "No results") delay(5)
            } ?: fail("Timed out waiting for the matches to clear in:\n${panel.text}")
        }
    }

    @Test
    fun `escape closes the find bar before it cancels anything`() {
        val panel = panel()
        onEdt { panel.findBar.open() }
        panel.press("console-cancel")
        assertFalse(onEdt { panel.findBar.isOpen })
    }
    @Test
    fun `two exclamation marks run the last line again and show it in their place`() {
        val panel = panel()
        panel.enter("add neurons 1", "Added Neuron_1.")
        panel.enter("!!", "> add neurons 1\nAdded Neuron_2.")
        assertFalse("!!" in panel.text, panel.text)
    }

    @Test
    fun `the line a reference stands for is what goes in the history`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.enter("!! | grep net", "> ls | grep net\nnet1\n")
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("\n> ls | grep net"), panel.text)
    }

    @Test
    fun `a reference to a line the history lacks is reported and not recorded`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.enter("!99", "> !99\nThe history has no line 99. Enter history for the numbers.\n")
        panel.press("console-previous")
        assertTrue(panel.text.endsWith("\n> ls"), panel.text)
    }

    @Test
    fun `a pasted reference stands for the line pasted before it`() {
        val panel = panel()
        onEdt { panel.pasteText("add neurons 1\n!!\n") }
        panel.awaitText("> add neurons 1\nAdded Neuron_2.")
    }

    @Test
    fun `a pasted reference to a line the history lacks keeps the lines after it from running`() {
        val panel = panel()
        onEdt { panel.pasteText("add neurons 1\n!nope\nadd neurons 5\n") }
        panel.awaitText(
            "> !nope\nNo line in the history starts with nope.\nStopped here. 1 pasted line was not run:\n  add neurons 5\n"
        )
        assertFalse("Neuron_2" in panel.text, panel.text)
    }

    @Test
    fun `tab puts the line a reference stands for in the input without running it`() {
        val panel = panel()
        panel.enter("add neurons 1", "Added Neuron_1.")
        panel.type("!add")
        panel.press("console-complete")
        assertTrue(panel.text.endsWith("\n> add neurons 1"), panel.text)
        assertFalse("Neuron_2" in panel.text, panel.text)
    }

    @Test
    fun `tab on a reference to a line the history lacks says so and leaves the input`() {
        val panel = panel()
        panel.type("!rm")
        panel.press("console-complete")
        assertTrue(panel.text.endsWith("No line in the history starts with rm.\n> !rm"), panel.text)
    }

    @Test
    fun `history lists the lines entered with their numbers, itself included`() {
        val panel = panel()
        panel.enter("ls", "net1\n")
        panel.enter("help ls", "List contents")
        panel.enter("history", "> history\n1  ls\n2  help ls\n3  history\n")
        panel.enter("history 1", "> history 1\n4  history 1\n")
    }
}
