package com.intuition.szscooter.ui

import com.intuition.szscooter.R
import com.intuition.szscooter.core.BmsProblem
import com.intuition.szscooter.core.BmsSample

/** What the battery complains about, in words. */
object Words {
    fun hasCutOff(s: BmsSample?) = s != null && !s.dischargeAllowed

    fun cutReason(p: BmsProblem?) = when (p) {
        BmsProblem.CELL_TOO_LOW -> R.string.cut_low
        BmsProblem.CELL_TOO_HIGH -> R.string.cut_high
        BmsProblem.TOO_MUCH_CURRENT -> R.string.cut_current
        BmsProblem.TOO_HOT -> R.string.cut_hot
        BmsProblem.TOO_COLD -> R.string.cut_cold
        BmsProblem.SHORT_CIRCUIT -> R.string.cut_short_circuit
        BmsProblem.SWITCHED_OFF -> R.string.cut_off_switched
        BmsProblem.CELLS_UNEVEN -> R.string.cut_uneven
        BmsProblem.OTHER, null -> R.string.cut_other
    }

    fun warning(p: BmsProblem) = when (p) {
        BmsProblem.CELL_TOO_LOW -> R.string.warn_low
        BmsProblem.CELL_TOO_HIGH -> R.string.warn_high
        BmsProblem.TOO_MUCH_CURRENT -> R.string.warn_current
        BmsProblem.TOO_HOT -> R.string.warn_hot
        BmsProblem.TOO_COLD -> R.string.warn_cold
        BmsProblem.CELLS_UNEVEN -> R.string.warn_uneven
        BmsProblem.SHORT_CIRCUIT, BmsProblem.SWITCHED_OFF, BmsProblem.OTHER -> R.string.warn_other
    }
}
