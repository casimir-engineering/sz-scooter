package com.intuition.szscooter.bms

import com.intuition.szscooter.FoundBattery

/** Release builds know real batteries only; the debug build has the other half of this. */
internal object BmsDebug {
    fun owns(address: String) = false
    fun transport(address: String): Transport? = null
    fun extraBatteries(): List<FoundBattery> = emptyList()
}
