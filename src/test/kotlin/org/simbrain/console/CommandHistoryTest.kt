package org.simbrain.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
}
