package com.jiushuin.miniwindow.core

/** One publication per preferences transaction. Zero means system DPI or unlimited count. */
data class WindowOptions(
    val dpi: Int = 0,
    val portrait: Int = 75,
    val landscape: Int = 90,
    val miniature: Int = 20,
    val dim: Int = 0,
    val manualRotation: Boolean = false,
    val limit: Int = 4,
) {
    fun normalized() = copy(
        dpi = if (dpi <= 100) 0 else dpi.coerceIn(160, 560),
        portrait = portrait.coerceIn(40, 90),
        landscape = landscape.coerceIn(40, 95),
        miniature = miniature.coerceIn(14, 45),
        dim = dim.coerceIn(0, 100),
        limit = limit.coerceIn(0, 32),
    )

    val portraitScale get() = portrait * 0.01f
    val landscapeScale get() = landscape * 0.01f
    val miniatureScale get() = miniature * 0.01f
    val dimScale get() = dim * 0.01f
}

data class WindowKey(val packageName: String, val userId: Int)
data class HandoffKey(val taskId: Int, val app: WindowKey)

/** Only the currently staged gesture can commit. Identity guards against a late timer. */
class Handoff<T : Any> {
    class Ticket<T : Any>(val key: HandoffKey, val window: T)
    @Volatile var pending: Ticket<T>? = null
        private set

    fun stage(key: HandoffKey, window: T): Ticket<T> {
        check(pending == null)
        return Ticket(key, window).also { pending = it }
    }

    fun take(key: HandoffKey): T? {
        val ticket = pending ?: return null
        return if (ticket.key == key) remove(ticket) else null
    }

    fun remove(ticket: Ticket<T>): T? {
        if (ticket !== pending) return null
        pending = null
        return ticket.window
    }
}
