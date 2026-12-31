package com.jiushuin.miniwindow.core

import kotlin.math.abs

object MiniWindowPlacement {
    data class Slot(val left: Boolean, val center: Int, val height: Int)

    /**
     * On each edge, every neighbour excludes an interval of possible centres.
     * A nearest free centre is either the request or one of the interval ends.
     * On a crowded edge also consider the points where overlap changes slope.
     */
    fun choose(
        desired: Slot, first: Int, last: Int, gap: Int, occupied: List<Slot>,
    ): Slot {
        val low = minOf(first, last)
        val high = maxOf(first, last)
        val target = desired.center.coerceIn(low, high)
        val h = desired.height.coerceAtLeast(1)
        var best = desired.copy(center = target)
        var cost = Long.MAX_VALUE
        var travel = Long.MAX_VALUE
        for (left in listOf(desired.left, !desired.left)) {
            val peers = occupied.filter { it.left == left }
            fun inspect(y: Int) {
                val center = y.coerceIn(low, high)
                val distance = abs(center.toLong() - target)
                var penalty = 0L
                for (p in peers) {
                    val delta = abs(center.toLong() - p.center)
                    val intrusion = (h + p.height + 1) / 2 + gap - delta
                    if (intrusion <= 0L) continue
                    val overlap = (intrusion - gap).coerceIn(0L, minOf(h, p.height).toLong())
                    penalty += overlap * 1024 + intrusion
                }
                if (penalty < cost || penalty == cost && distance < travel) {
                    best = Slot(left, center, h)
                    cost = penalty
                    travel = distance
                }
            }
            inspect(target)
            if (cost == 0L && travel == 0L) return best
            inspect(low)
            inspect(high)
            for (p in peers) {
                val radius = (p.height + h + 1) / 2
                inspect(p.center - radius - gap)
                inspect(p.center + radius + gap)
                if (cost > 0) {
                    inspect(p.center - radius)
                    inspect(p.center + radius)
                }
            }
            if (cost == 0L) return best
        }
        return best
    }
}
