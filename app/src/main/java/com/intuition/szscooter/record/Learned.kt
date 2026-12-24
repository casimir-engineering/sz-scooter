package com.intuition.szscooter.record

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What the app has learned about each battery, without the places and the address that are kept beside it. */
internal class LearnedBattery(val address: String?, val inUse: Boolean, val ownersAh: Float?, val saved: String?)

internal fun learnedJson(batteries: List<LearnedBattery>): String {
    val list = JSONArray()
    for (b in batteries) {
        val o = JSONObject()
        o.put("code", b.address?.let(ConnectionLog::code) ?: JSONObject.NULL)
        o.put("in_use", b.inUse)
        b.ownersAh?.let { o.put("nominal_ah_by_owner", it.toString().toDouble()) }
        try {
            val saved = JSONObject(b.saved ?: "{}")
            for (part in listOf("battery", "consumption")) {
                val text = saved.optString(part)
                if (text.isNotEmpty()) o.put(part, JSONObject(text))
            }
        } catch (e: JSONException) {
            o.put("unreadable", true)
        }
        list.put(o)
    }
    return JSONObject().put("time_ms", System.currentTimeMillis()).put("batteries", list).toString(1)
}
