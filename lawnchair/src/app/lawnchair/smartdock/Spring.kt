package app.lawnchair.smartdock

import kotlin.math.abs

/** A damped spring that chases [target]. Units are whatever the caller animates. */
class Spring(private val stiffness: Float, private val damping: Float, private val rest: Float = 0.05f) {
    var value = 0f
    var velocity = 0f
    var target = 0f

    fun snapTo(to: Float) {
        value = to
        target = to
        velocity = 0f
    }

    /** Moves on by [dt] seconds. Returns whether the spring is still moving. */
    fun step(dt: Float): Boolean {
        if (value == target && velocity == 0f) return false
        // Four small steps keep stiff springs stable when a frame comes late.
        val h = dt / 4
        repeat(4) {
            velocity += ((target - value) * stiffness - velocity * damping) * h
            value += velocity * h
        }
        if (abs(target - value) < rest && abs(velocity) < rest * 20) {
            snapTo(target)
            return false
        }
        return true
    }
}
