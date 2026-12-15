package org.simbrain.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File

class CommandHistoryTest {

    private fun tempFile() = File.createTempFile("command_history", ".txt").apply { deleteOnExit() }

    private val CommandHistory.lines get() = List(size) { getOrNull(it) }

    @Test
    fun `lines added are read back from the file, oldest first`() {
        val file = tempFile()
        CommandHistory(file).apply {
            add("ls")
            add("add neurons 5")
        }
        assertEquals(listOf("ls", "add neurons 5"), CommandHistory(file).lines)
    }

    @Test
    fun `blank lines and immediate repeats are not added`() {
        val history = CommandHistory()
        listOf("ls", "ls", "  ", "cd net1", "ls").forEach(history::add)
        assertEquals(listOf("ls", "cd net1", "ls"), history.lines)
    }

    @Test
    fun `only the newest lines of a long file are kept`() {
        val file = tempFile()
        file.writeText((1..10).joinToString("\n", postfix = "\n") { "ls $it" })
        assertEquals(listOf("ls 8", "ls 9", "ls 10"), CommandHistory(file, maxSavedLines = 3).lines)
        assertEquals(listOf("ls 8", "ls 9", "ls 10"), file.readLines())
    }

    @Test
    fun `the file is left alone until the history is used`() {
        val file = tempFile()
        val saved = (1..10).joinToString("\n", postfix = "\n") { "ls $it" }
        file.writeText(saved)
        val history = CommandHistory(file, maxSavedLines = 3)
        assertEquals(saved, file.readText())
        assertEquals(3, history.size)
    }

    @Test
    fun `text with line breaks is added as its lines`() {
        val file = tempFile()
        val history = CommandHistory(file)
        history.add("ls\ncd net1")
        assertEquals(listOf("ls", "cd net1"), history.lines)
        assertEquals(history.lines, CommandHistory(file).lines)
    }

    @Test
    fun `a file that does not exist gives an empty history and is created by the first line`() {
        val file = tempFile().apply { delete() }
        val history = CommandHistory(file)
        assertEquals(0, history.size)
        history.add("ls")
        assertEquals(listOf("ls"), file.readLines())
    }

    @Test
    fun `search finds the nearest line containing the text in either direction, ignoring case`() {
        val history = CommandHistory()
        listOf("ls net1", "add neurons 5", "ls", "cd Net1").forEach(history::add)
        assertEquals(3, history.search("net1", 3))
        assertEquals(0, history.search("net1", 2))
        assertEquals(3, history.search("NET1", 1, step = 1))
        assertNull(history.search("synapse", 3))
        assertNull(history.search("ls", -1))
    }

    @Test
    fun `search passes over lines the same as the one excepted`() {
        val history = CommandHistory()
        listOf("ls net1", "ls", "cd net1", "ls").forEach(history::add)
        assertEquals(0, history.search("ls", 2, except = "ls"))
    }
    private fun problemWith(history: CommandHistory, line: String) =
        assertThrows(CommandException::class.java) { history.expand(line) }.message

    @Test
    fun `a line starting with an exclamation mark stands for the earlier line it refers to`() {
        val history = CommandHistory()
        listOf("ls net1", "add neurons 5", "cd net1", "ls").forEach(history::add)
        assertEquals("ls", history.expand("!!"))
        assertEquals("add neurons 5", history.expand("!2"))
        assertEquals("cd net1", history.expand("!-2"))
        assertEquals("add neurons 5", history.expand("!ADD"))
        assertEquals("ls", history.expand("  !ls"))
    }

    @Test
    fun `what follows a reference is kept after the line it stands for`() {
        val history = CommandHistory()
        listOf("ls net1", "add neurons 5").forEach(history::add)
        assertEquals("ls net1 | grep Neuron", history.expand("!1 | grep Neuron"))
        assertEquals("add neurons 5| grep Neuron", history.expand("!!| grep Neuron"))
        assertEquals("add neurons 5 in=net2", history.expand("!add in=net2"))
    }

    @Test
    fun `a line that does not start with a reference is left as it is`() {
        val history = CommandHistory().apply { add("ls") }
        val lines = listOf("ls net1 where activation != 0", "set net1/Neuron_1 label=\"Hi!\"", "!", "! ls", "# !!", "")
        assertEquals(lines, lines.map(history::expand))
    }

    @Test
    fun `a reference to a line that is not there is reported`() {
        assertEquals("The history is empty.", problemWith(CommandHistory(), "!!"))
        val history = CommandHistory()
        listOf("ls", "cd net1").forEach(history::add)
        assertEquals("The history has no line 9. Enter history for the numbers.", problemWith(history, "!9"))
        assertEquals("The history has no line 0. Enter history for the numbers.", problemWith(history, "!0"))
        assertEquals("The history has only 2 line(s).", problemWith(history, "!-3"))
        assertEquals("No line in the history starts with rm.", problemWith(history, "!rm net1"))
        assertEquals(
            "The history has no line 99999999999. Enter history for the numbers.",
            problemWith(history, "!99999999999")
        )
        assertEquals("The history has only 2 line(s).", problemWith(history, "!-99999999999"))
    }

    @Test
    fun `a number is a line number only when a word ends after it`() {
        val history = CommandHistory()
        listOf("ls", "2d net1").forEach(history::add)
        assertEquals("ls|grep net", history.expand("!1|grep net"))
        assertEquals("2d net1", history.expand("!2d"))
        assertEquals("No line in the history starts with 1layer.", problemWith(history, "!1layer"))
        assertEquals("No line in the history starts with +1.", problemWith(history, "!+1"))
    }
}
