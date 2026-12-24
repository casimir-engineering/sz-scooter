package com.intuition.szscooter.bms

import android.content.Context
import com.intuition.szscooter.BmsLink
import com.intuition.szscooter.BmsScanner

object BmsFactory {
    fun link(context: Context): BmsLink = AntLink(context.applicationContext)
    fun scanner(context: Context): BmsScanner = AntScanner(context.applicationContext)
}
