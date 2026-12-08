package com.controleremulator.editor

import com.controleremulator.layout.PadLayout

/**
 * Bounded undo/redo over whole-layout snapshots.
 *
 * Layouts are a few dozen numbers, so full snapshots are simpler and safer than
 * command objects. Usage: call [push] with the layout state BEFORE a change is
 * applied. [undo] and [redo] take the current state and return the state to
 * switch to, or null when there is nothing to do.
 *
 * Every layout that goes in is deep-copied, and every layout that comes out is a
 * copy this stack no longer references, so callers can adopt it directly.
 */
class UndoStack(private val capacity: Int = DEFAULT_CAPACITY) {
    private val undoDeque = ArrayDeque<PadLayout>()
    private val redoDeque = ArrayDeque<PadLayout>()

    val canUndo: Boolean get() = undoDeque.isNotEmpty()
    val canRedo: Boolean get() = redoDeque.isNotEmpty()

    /** Record the state before a change. Clears redo history. Drops the oldest when full. */
    fun push(before: PadLayout) {
        undoDeque.addLast(before.deepCopy())
        while (undoDeque.size > capacity) undoDeque.removeFirst()
        redoDeque.clear()
    }

    fun undo(current: PadLayout): PadLayout? {
        if (undoDeque.isEmpty()) return null
        redoDeque.addLast(current.deepCopy())
        while (redoDeque.size > capacity) redoDeque.removeFirst()
        return undoDeque.removeLast()
    }

    fun redo(current: PadLayout): PadLayout? {
        if (redoDeque.isEmpty()) return null
        undoDeque.addLast(current.deepCopy())
        while (undoDeque.size > capacity) undoDeque.removeFirst()
        return redoDeque.removeLast()
    }

    fun clear() {
        undoDeque.clear()
        redoDeque.clear()
    }

    companion object {
        const val DEFAULT_CAPACITY = 50
    }
}
