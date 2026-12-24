package com.intuition.szscooter.ui

import android.app.Activity
import com.intuition.szscooter.BmsScanner
import com.intuition.szscooter.Controller

/** Made-up batteries and rides exist in debug builds only. */
object Demo {
    fun controller(@Suppress("UNUSED_PARAMETER") activity: Activity): Controller? = null
    fun opensAtChoice(@Suppress("UNUSED_PARAMETER") activity: Activity) = true
    fun scanner(@Suppress("UNUSED_PARAMETER") activity: Activity): BmsScanner? = null
}
