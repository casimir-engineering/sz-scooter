package com.intuition.szscooter

import android.os.SystemClock

/**
 * The time of day, carried on by the phone's steady clock. When the phone's time is set right or changed in the middle
 * of a ride, everything measured keeps the same even flow.
 */
object Clock {
    @Volatile private var offset = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    fun now(): Long = offset + SystemClock.elapsedRealtime()

    /** Takes over the phone's time again. Not during a ride. */
    fun follow() {
        val real = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        if (kotlin.math.abs(real - offset) > 500) offset = real
    }
}
