package com.jiushuin.miniwindow.core

/**
 * Only changes from empty to nonempty and back cross the process boundary.
 * The parity and ordering of a single counter encode both state and freshness.
 */
class WindowPresence {
    @Volatile var revision = 0L
        private set
    val active get() = revision and 1L != 0L

    @Synchronized fun publish(nonempty: Boolean): Long? {
        if (active == nonempty) return null
        revision += 1
        return revision
    }

    @Synchronized fun receive(value: Long) {
        if (value > revision) revision = value
    }
}
