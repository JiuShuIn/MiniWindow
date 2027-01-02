package com.jiushuin.miniwindow.core

import com.jiushuin.miniwindow.core.MiniWindowPlacement.Slot
import kotlin.math.abs
import kotlin.math.exp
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

    @Test fun dragInertiaMatchesViscousDecayWithoutOvershoot() {
        val startX = 10f
        val startY = -20f
        val vx = 1500f
        val vy = -840f
        val decay = WindowGeometry.DRAG_INERTIA_DECAY.toDouble()
        val targetX = (startX + vx / WindowGeometry.DRAG_INERTIA_DECAY)
        val targetY = (startY + vy / WindowGeometry.DRAG_INERTIA_DECAY)
        val spring = WindowSpring(
            WindowGeometry.DRAG_INERTIA_STIFFNESS,
            WindowGeometry.DRAG_INERTIA_DAMPING,
            restOffset = 0.4,
            restVelocity = 6.0,
        ).apply {
            reset(startX, targetX, vx, startY, targetY, vy)
        }
        var prevX = startX
        var prevY = startY
        var finishedAt = -1.0
        for (frame in 1..120) {
            val t = frame / 120.0
            val done = spring.sample(t)
            val expectedX = startX + (vx / decay) * (1.0 - exp(-decay * t))
            val expectedY = startY + (vy / decay) * (1.0 - exp(-decay * t))
            if (!done) {
                assertEquals(expectedX.toFloat(), spring.x, if (spring.x == targetX) 0.41f else 0.01f)
                assertEquals(expectedY.toFloat(), spring.y, if (spring.y == targetY) 0.41f else 0.01f)
            }
            assertTrue("horizontal overshoot or reversal at $t", spring.x >= prevX && spring.x <= targetX)
            assertTrue("vertical overshoot or reversal at $t", spring.y <= prevY && spring.y >= targetY)
            prevX = spring.x
            prevY = spring.y
            if (done) {
                finishedAt = t
                break
            }
        }
        assertTrue("expected settle before 0.55s, got $finishedAt", finishedAt in 0.0..0.55)
        assertEquals(targetX, spring.x, 0f)
        assertEquals(targetY, spring.y, 0f)
    }

    @Test fun clampedDragInertiaCushionsAndSettlesAtExactTarget() {
        val spring = WindowSpring(
            WindowGeometry.DRAG_INERTIA_STIFFNESS,
            WindowGeometry.DRAG_INERTIA_DAMPING,
            restOffset = 0.4,
            restVelocity = 6.0,
        ).apply {
            reset(0f, 30f, 2000f, 0f, 0f, 0f)
        }
        var peakX = 0f
        var settled = false
        for (frame in 1..180) {
            val done = spring.sample(frame / 120.0)
            if (spring.x > peakX) peakX = spring.x
            if (done) {
                assertEquals(30f, spring.x, 0f)
                assertEquals(0f, spring.y, 0f)
                assertTrue("must cushion past clamped target before settling", peakX > 31f)
                settled = true
                break
            }
        }
        assertTrue("clamped inertia spring should settle cleanly", settled)
    }

    @Test fun miniWindowTransitionSpringSettlesPromptly() {
        fun settleTime(stiffness: Float, damping: Float, restOffset: Double, restVelocity: Double): Double {
            val spring = WindowSpring(stiffness, damping, restOffset, restVelocity).apply {
                reset(900f, 0f, 0f, 0f, 0f, 0f)
            }
            for (frame in 1..240) {
                val t = frame / 120.0
                if (spring.sample(t)) {
                    assertEquals(0f, spring.x, 0f)
                    assertEquals(0f, spring.y, 0f)
                    return t
                }
            }
            return -1.0
        }
        val tuned = settleTime(310f, 0.85f, 0.85, 18.0)
        val previous = settleTime(260f, 0.82f, 0.25, 1.0)
        assertTrue("expected tuned settle <= 0.52s, got $tuned", tuned in 0.0..0.52)
        assertTrue("expected tuned ($tuned) earlier than previous ($previous)", tuned < previous)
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
