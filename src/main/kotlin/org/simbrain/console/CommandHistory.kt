/**
 * The lines entered at a command console, oldest first, which the up arrow steps back through and Ctrl+R searches. A
 * history given a file starts with the lines saved there and adds each new line to it, so they are there the next time
 * Simbrain starts. The file is not read until the history is first used. Used from the event thread only.
 */
package org.simbrain.console

import org.simbrain.util.getSimbrainConfigDirectory
import java.io.File

private const val MAX_SAVED_LINES = 1000

/** The history the consoles of the application share, kept in the Simbrain configuration directory. */
val savedCommandHistory by lazy { CommandHistory(File(getSimbrainConfigDirectory(), "command_history.txt")) }

/**
 * @param file where the lines are kept between sessions, or null to keep them only in memory
 * @param maxSavedLines how many of the newest lines in the file are kept when it is read
 */
class CommandHistory(private val file: File? = null, maxSavedLines: Int = MAX_SAVED_LINES) {

    private val lines by lazy {
        val lines = mutableListOf<String>()
        // A history that can't be read or saved still works for the session
        runCatching {
            if (file != null && file.isFile) {
                val saved = file.readLines().filter { it.isNotBlank() }
                lines += saved.takeLast(maxSavedLines)
                if (saved.size > maxSavedLines) file.writeText(lines.joinToString("\n", postfix = "\n"))
            }
        }
        lines
    }

    val size get() = lines.size

    fun getOrNull(index: Int) = lines.getOrNull(index)

    /**
     * Add [text] as the newest line, unless it is blank or repeats the line before it. Text with line breaks in it is
     * added as its lines, since that is how the file would give it back.
     */
    fun add(text: String) {
        for (line in text.lines()) {
            if (line.isBlank() || line == lines.lastOrNull()) continue
            lines += line
            runCatching { file?.appendText(line + "\n") }
        }
    }

    /**
     * The index of the nearest line containing [query], ignoring case, looking from [from] toward older lines, or
     * toward newer ones if [step] is 1. Lines the same as [except] are passed over.
     */
    fun search(query: String, from: Int, step: Int = -1, except: String? = null): Int? {
        var index = from
        while (index in lines.indices) {
            val line = lines[index]
            if (line != except && line.contains(query, ignoreCase = true)) return index
            index += step
        }
        return null
    }
}
