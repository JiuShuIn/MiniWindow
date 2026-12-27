package com.jiushuin.miniwindow.data

/** Notification targets have one slot per package. Favorites have one slot per profile. */
internal object SelectionKeys {
    fun toggle(current: Set<String>, pkg: String, user: Int, checked: Boolean, notification: Boolean): Set<String> {
        val key = "$pkg#$user"
        if (!checked) return current - key
        if (!notification) return current + key
        return current.filterNotTo(linkedSetOf()) { it.startsWith("$pkg#") }.apply { add(key) }
    }

    /** Bulk selection preserves explicit choices, preferring the owner over a duplicate clone. */
    fun missing(current: Set<String>, visible: List<Pair<String, Int>>, notification: Boolean): List<Pair<String, Int>> {
        if (!notification) return visible.distinct().filterNot { (pkg, user) -> "$pkg#$user" in current }
        val taken = current.mapTo(hashSetOf()) { it.substringBefore('#') }
        val candidates = linkedMapOf<String, Int>()
        for ((pkg, user) in visible) {
            if (pkg !in taken) candidates[pkg] = minOf(user, candidates[pkg] ?: user)
        }
        return candidates.toList()
    }
}
