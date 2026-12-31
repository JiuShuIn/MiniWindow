package com.jiushuin.miniwindow.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** All windows share the same Room executor. Reads are ordered with earlier user edits. */
class AppSelectionRepository(context: Context) {
    private val store = AppSelectionDatabase.open(context)
    private val rows = store.selections()
    private val queue = store.transactionExecutor.asCoroutineDispatcher()
    val quickCount = rows.favoriteCount()
    val notificationCount = rows.notificationCount()

    suspend fun favorites() = withContext(queue) { rows.favorites() }

    suspend fun selected(notification: Boolean) = withContext(queue) {
        if (notification) rows.notifications().mapTo(hashSetOf()) { SelectionKeys.key(it.packageName, it.userId) }
        else rows.favorites().mapTo(hashSetOf()) { SelectionKeys.key(it.packageName, it.userId) }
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

/** Notification targets have one slot per package. Favorites have one slot per profile. */
internal object SelectionKeys {
    fun key(pkg: String, user: Int) = "$pkg#$user"

    fun toggle(current: Set<String>, pkg: String, user: Int, checked: Boolean, notification: Boolean): Set<String> {
        val selected = key(pkg, user)
        if (!checked) return current - selected
        if (!notification) return current + selected
        val prefix = "$pkg#"
        return current.filterNotTo(linkedSetOf()) { it.startsWith(prefix) }.apply { add(selected) }
    }

    /** Bulk selection preserves explicit choices, preferring the owner over a duplicate clone. */
    fun missing(current: Set<String>, visible: List<Pair<String, Int>>, notification: Boolean): List<Pair<String, Int>> {
        if (!notification) return visible.distinct().filterNot { (pkg, user) -> key(pkg, user) in current }
        val taken = current.mapTo(hashSetOf()) { it.substringBefore('#') }
        val candidates = linkedMapOf<String, Int>()
        for ((pkg, user) in visible) {
            if (pkg !in taken) candidates[pkg] = minOf(user, candidates[pkg] ?: user)
        }
        return candidates.toList()
    }
}
