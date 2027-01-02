package com.jiushuin.miniwindow.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Closed form of a damped spring. Both coordinates share one time basis, so
 * dropped frames do not slow the clock or require catch-up integration.
 */
class WindowSpring(
    stiffness: Float,
    dampingRatio: Float,
    private val restOffset: Double = 0.25,
    private val restVelocity: Double = 1.0,
) {
    private val speed = sqrt(stiffness.toDouble())
    private val decay = speed * dampingRatio
    private val frequency = sqrt(abs(stiffness - decay * decay))
    private var positionFactor = 0.0
    private var velocityFactor = 0.0
    private var speedFactor = 0.0

    private class Axis {
        var value = 0f
        var target = 0f
        var distance = 0.0
        var initialVelocity = 0.0

        fun reset(start: Float, end: Float, velocity: Float) {
            value = start
            target = end
            distance = start.toDouble() - end
            initialVelocity = velocity.toDouble()
        }
    }

    private val horizontal = Axis()
    private val vertical = Axis()
    val x get() = horizontal.value
    val y get() = vertical.value

    fun reset(x: Float, targetX: Float, vx: Float, y: Float, targetY: Float, vy: Float) {
        horizontal.reset(x, targetX, vx)
        vertical.reset(y, targetY, vy)
    }

    /** Returns true on the final sample. No per-frame objects or work while idle. */
    fun sample(seconds: Double): Boolean {
        if (seconds >= 3.0) {
            horizontal.value = horizontal.target
            vertical.value = vertical.target
            return true
        }
        val base: Double
        when {
            frequency < 1e-6 -> {
                base = exp(-decay * seconds)
                velocityFactor = base * seconds
            }
            decay < speed -> {
                val envelope = exp(-decay * seconds)
                base = envelope * cos(frequency * seconds)
                velocityFactor = envelope * sin(frequency * seconds) / frequency
            }
            else -> {
                val slow = exp((-decay + frequency) * seconds)
                val fast = exp((-decay - frequency) * seconds)
                base = (slow + fast) * 0.5
                velocityFactor = (slow - fast) * 0.5 / frequency
            }
        }
        positionFactor = base + decay * velocityFactor
        speedFactor = base - decay * velocityFactor
        val doneX = evaluate(horizontal)
        val doneY = evaluate(vertical)
        return doneX && doneY
    }

    private fun evaluate(axis: Axis): Boolean {
        val offset = axis.distance * positionFactor + axis.initialVelocity * velocityFactor
        val velocity = axis.initialVelocity * speedFactor - speed * speed * axis.distance * velocityFactor
        // Below a quarter pixel of remaining motion at rest, snap to the exact target.
        val resting = abs(offset) < restOffset && abs(velocity) < restVelocity
        axis.value = if (resting) axis.target else (axis.target + offset).toFloat()
        return resting
    }
}
