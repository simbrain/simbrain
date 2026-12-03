/**
 * The undo and redo stacks shared by editors that support undo, such as the network panel and image world. Each editor
 * supplies its own [UndoManager.UndoableAction]s; this file knows nothing about what they change.
 */
package org.simbrain.util

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.simbrain.util.UndoManager.UndoableAction
import java.util.*

/**
 * Manage undo / redo operations.
 *
 * Related code can be found in callers to [addUndoableAction].
 *
 * @param maxBytes the most memory the stacks may hold, by [UndoableAction.sizeBytes]. The oldest actions are forgotten
 * first, and an action larger than this on its own is not kept at all.
 */
class UndoManager(var maxBytes: Long = Long.MAX_VALUE) {

    /** Held while an action is undone or redone, and by [exclusive]. */
    private val lock = Mutex()

    /**
     * All actions that can be undone are pushed to this stack.
     */
    val undoStack = Stack<UndoableAction>()

    /**
     * When an action is undone, it is popped off the undo stack and pushed on
     * to this stack.
     */
    val redoStack = Stack<UndoableAction>()

    /**
     * Called after either stack changes, on the thread that changed it.
     */
    var onChanged: () -> Unit = {}

    fun addUndoableAction(action: UndoableAction) {
        undoStack.push(action)
        redoStack.removeAllElements()
        while (undoStack.isNotEmpty() && undoStack.sumOf { it.sizeBytes } > maxBytes) {
            undoStack.removeAt(0)
        }
        onChanged()
    }

    fun addUndoableAction(
        description: String,
        undo: suspend () -> Unit,
        redo: suspend () -> Unit
    ) {
        addUndoableAction(undoableAction(description, undo, redo))
    }

    /**
     * Run [block] with nothing being undone or redone meanwhile: an undo or redo asked for while it runs waits for it
     * to finish, and it waits for one already under way. For a change that takes a while and records itself at the
     * end, which would otherwise land on top of a history that had moved under it. An action's own undo and redo
     * already run this way and must not call this.
     */
    suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock { block() }

    /**
     * Undo the last undoable action.
     *
     * @return the action undone, or null if there was nothing to undo
     */
    suspend fun undo(): UndoableAction? = lock.withLock {
        if (undoStack.isEmpty()) return null
        val lastEvent = undoStack.pop()
        lastEvent.undo()
        redoStack.push(lastEvent)
        onChanged()
        lastEvent
    }

    /**
     * Redo the last undone action.
     *
     * @return the action redone, or null if there was nothing to redo
     */
    suspend fun redo(): UndoableAction? = lock.withLock {
        if (redoStack.isEmpty()) return null
        val redoEvent = redoStack.pop()
        redoEvent.redo()
        undoStack.push(redoEvent)
        onChanged()
        redoEvent
    }

    /**
     * Forget every action.
     */
    fun clear() {
        undoStack.removeAllElements()
        redoStack.removeAllElements()
        onChanged()
    }

    interface UndoableAction {
        val description: String

        /**
         * Memory this action keeps alive, counted against [UndoManager]'s limit.
         */
        val sizeBytes: Long get() = 0
        suspend fun undo()
        suspend fun redo()
    }

}

fun undoableAction(
    description: String,
    undo: suspend () -> Unit,
    redo: suspend () -> Unit) =
    object : UndoableAction {

        override val description = description

        override suspend fun undo() {
            undo()
        }

        override suspend fun redo() {
            redo()
        }
    }
