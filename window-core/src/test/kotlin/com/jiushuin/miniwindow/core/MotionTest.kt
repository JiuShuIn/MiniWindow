package com.jiushuin.miniwindow.core

import com.jiushuin.miniwindow.core.MiniWindowPlacement.Slot
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class MotionTest {
    @Test fun frameRateAndDroppedSamplesDoNotChangePosition() {
        for (ratio in listOf(0.65f,1f,1.4f)) {
            fun spring() = WindowSpring(420f,ratio).apply { reset(89f,10f,-256f,0f,752f,48f) }
            val direct = spring().apply { sample(0.5) }
            for (rate in listOf(60,90,120,144)) {
                val animation = spring()
                repeat(rate/2) { animation.sample((it+1).toDouble()/rate) }
                assertEquals(direct.x,animation.x,0.0001f)
                assertEquals(direct.y,animation.y,0.0001f)
                assertTrue(animation.sample(3.1))
                assertEquals(10f,animation.x,0f)
                assertEquals(752f,animation.y,0f)
            }
        }
    }

    @Test fun retargetingResetsBothAxes() {
        val motion = WindowSpring(350f,1f)
        motion.reset(50f,250f,70f,500f,100f,30f)
        motion.sample(0.1)
        motion.reset(60f,60f,0f,120f,120f,0f)
        assertTrue(motion.sample(0.0))
        assertEquals(60f,motion.x,0f)
        assertEquals(120f,motion.y,0f)
    }

    @Test fun switchEdgesOnlyWhenNeeded() {
        val wanted = Slot(true,40,21)
        assertEquals(wanted.copy(center = 66), MiniWindowPlacement.choose(wanted,100,20,4,listOf(Slot(true,40,22))))
        assertEquals(wanted.copy(left = false), MiniWindowPlacement.choose(wanted,0,50,4,listOf(Slot(true,25,90))))
        assertEquals(wanted.copy(center = 100), MiniWindowPlacement.choose(wanted,100,100,4,emptyList()))
    }

    @Test fun placementMatchesExhaustiveNearestAvailablePixel() {
        val r = Random(876)
        repeat(2000) {
            val wanted = Slot(r.nextBoolean(),r.nextInt(-100,200),r.nextInt(10,41))
            val peers = List(r.nextInt(12)) { Slot(r.nextBoolean(),r.nextInt(1,101),r.nextInt(1,56)) }
            val actual = MiniWindowPlacement.choose(wanted,0,100,4,peers)
            assertTrue(actual.center in 0..100)
            for (edge in listOf(wanted.left,!wanted.left)) {
                val free = (0..100).filter { c -> peers.none { p ->
                    edge == p.left && 2*abs(c - p.center) < wanted.height + p.height + 8
                } }
                if (free.isNotEmpty()) {
                    assertEquals(edge,actual.left)
                    assertTrue(actual.center in free)
                    assertEquals(free.minOf { abs(it - wanted.center) },abs(actual.center - wanted.center))
                    break
                }
            }
        }
    }
}
