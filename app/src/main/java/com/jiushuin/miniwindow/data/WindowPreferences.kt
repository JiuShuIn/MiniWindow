package com.jiushuin.miniwindow.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** All windows share the same Room executor. Reads are ordered with earlier user edits. */
class WindowPreferences(context: Context) {
    private val store = WindowStore.open(context)
    private val rows = store.selections()
    private val queue = store.transactionExecutor.asCoroutineDispatcher()
    val quickCount = rows.favoriteCount()
    val notificationCount = rows.notificationCount()

    suspend fun favorites() = withContext(queue) { rows.favorites() }

    suspend fun selected(notification: Boolean) = withContext(queue) {
        if (notification) rows.notifications().mapTo(hashSetOf()) { "${it.packageName}#${it.userId}" }
        else rows.favorites().mapTo(hashSetOf()) { "${it.packageName}#${it.userId}" }
    }

    private fun edit(action: Selections.() -> Unit) {
        store.transactionExecutor.execute {
            runCatching { store.runInTransaction { rows.action() } }
                .onFailure { Log.e("MiniWindow", "Selection transaction failed", it) }
        }
    }

    fun setSelected(notification: Boolean, pkg: String, user: Int, selected: Boolean) = edit {
        when {
            notification && selected -> listen(pkg, user)
            notification -> mute(pkg, user)
            selected -> pin(pkg, user)
            else -> unpin(pkg, user)
        }
    }

    fun addSelection(notification: Boolean, targets: List<Pair<String, Int>>) = edit {
        for ((pkg, user) in targets) if (notification) listen(pkg, user) else pin(pkg, user)
    }

    fun clearSelection(notification: Boolean) = edit {
        if (notification) muteAll() else unpinAll()
    }

    fun reorder(first: Favorite, second: Favorite) = edit {
        check(first.position != second.position && replaceSlots(first, second) == 2)
    }
}
