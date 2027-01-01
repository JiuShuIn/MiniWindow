package com.jiushuin.miniwindow.core

/**
 * The window thread owns writes. Readers (including Binder callers) take a single
 * immutable view of the display order and focus. No lock is held during a WM call.
 * Task callbacks use the reverse index on the owner thread.
 */
class WindowRegistry<W : Any> {
    class State<W : Any> internal constructor(
        private val byId: Map<Int, W>,
        val focused: Int,
    ) {
        val frontFirst = byId.values.reversed()
        val front = frontFirst.firstOrNull()
        val focusTarget = byId[focused]
        val size get() = byId.size
        operator fun get(id: Int): W? = byId[id]
        fun displays() = byId.keys.reversed().toIntArray()
    }

    private val ordered = linkedMapOf<Int, W>()
    private val stacks = hashMapOf<Int, LinkedHashSet<Int>>()
    private val owner = hashMapOf<Int, Int>()
    @Volatile var state: State<W> = State(emptyMap(), -1)
        private set

    fun attach(id: Int, item: W, focus: Boolean): Boolean {
        if (id <= 0 || id in ordered || ordered.values.any { it === item }) return false
        ordered[id] = item
        publish(if (focus) id else state.focused)
        return true
    }

    /** An old release callback must never detach a newer occupant of the same id. */
    fun detach(id: Int, expected: W): Boolean {
        if (ordered[id] !== expected) return false
        ordered.remove(id)
        stacks.remove(id)?.forEach { owner.remove(it) }
        publish(if (state.focused == id) -1 else state.focused)
        return true
    }

    /** Returns whether the platform must raise this window. */
    fun promote(id: Int, focus: Boolean): Boolean {
        val item = ordered[id] ?: return false
        val raise = item !== state.front
        if (raise) {
            ordered.remove(id)
            ordered[id] = item
        }
        val next = if (focus) id else state.focused
        if (raise || next != state.focused) publish(next)
        return raise
    }

    fun blur(id: Int): Boolean {
        if (id <= 0 || state.focused != id) return false
        publish(-1)
        return true
    }

    private fun publish(focus: Int) {
        state = State(ordered.toMap(), focus)
    }

    fun ownerOf(task: Int): Int? = owner[task]
    fun tasks(id: Int): List<Int> = stacks[id]?.toList().orEmpty()
    fun hasTasks(id: Int) = !stacks[id].isNullOrEmpty()
    fun topTask(id: Int): Int? = stacks[id]?.lastOrNull()

    /** Return the previous display only if the move emptied it. */
    fun route(task: Int, destination: Int, front: Boolean = false): Int? {
        if (task <= 0) return null
        val previous = owner[task]
        if (previous == destination) {
            if (front) {
                val stack = stacks.getValue(destination)
                if (stack.last() != task) {
                    stack.remove(task)
                    stack.add(task)
                }
            }
            return null
        }
        var emptied: Int? = null
        if (previous != null) {
            owner.remove(task)
            val stack = stacks.getValue(previous)
            stack.remove(task)
            if (stack.isEmpty()) {
                stacks.remove(previous)
                emptied = previous
            }
        }
        if (destination in ordered) {
            owner[task] = destination
            stacks.getOrPut(destination) { linkedSetOf() }.add(task)
        }
        return emptied
    }

    fun overflow(limit: Int, active: (W) -> Boolean): List<W> {
        if (limit <= 0 || state.size <= limit) return emptyList()
        return state.frontFirst.filter(active).drop(limit).reversed()
    }
}

/**
 * Only changes to primary input demand cross the process boundary.
 * The parity and ordering of a single counter encode both state and freshness.
 */
class WindowPresence {
    @Volatile var revision = 0L
        private set
    val active get() = revision and 1L != 0L

    fun publishInputDemand(focused: Boolean, pickerShowing: Boolean): Long? =
        publish(focused || pickerShowing)

    @Synchronized fun publish(nonempty: Boolean): Long? {
        if (active == nonempty) return null
        revision += 1
        return revision
    }

    @Synchronized fun receive(value: Long) {
        if (value > revision) revision = value
    }
}
