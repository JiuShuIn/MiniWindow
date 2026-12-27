package com.jiushuin.miniwindow.feature.sidebar

import android.icu.text.AlphabeticIndex
import android.icu.text.Collator
import java.util.Locale

/** Native ICU supplies pinyin buckets, including contextual labels for non-Latin names. */
internal class LetterIndex<T>(items: List<T>, label: (T) -> String) {
    private companion object {
        val index by lazy {
            AlphabeticIndex<String>(Locale.SIMPLIFIED_CHINESE)
                .addLabels(Locale.ENGLISH).buildImmutableIndex()
        }
        val order by lazy { Collator.getInstance(Locale.SIMPLIFIED_CHINESE).freeze() }
    }

    private val offsets = IntArray(26) { -1 }
    val rows: List<T>

    init {
        val buckets = Array(27) { mutableListOf<Pair<String,T>>() }
        for (item in items) {
            val name = label(item).trimStart()
            val bucket = index.getBucket(index.getBucketIndex(name))
            val key = bucket?.label?.uppercase(Locale.ROOT)?.singleOrNull()
            val slot = if (key != null && key in 'A'..'Z') key - 'A' else 26
            buckets[slot] += name to item
        }
        rows = buildList(items.size) {
            for ((slot, members) in buckets.withIndex()) {
                if (members.isEmpty()) continue
                if (slot < offsets.size) offsets[slot] = size
                members.sortWith { a, b -> order.compare(a.first, b.first) }
                members.forEach { add(it.second) }
            }
        }
    }

    fun position(letter: String): Int {
        val key = letter.singleOrNull()?.uppercaseChar() ?: return -1
        return offsets.getOrNull(key - 'A') ?: -1
    }
}
