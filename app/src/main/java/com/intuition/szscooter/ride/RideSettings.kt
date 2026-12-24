package com.intuition.szscooter.ride

import android.content.Context
import androidx.core.content.edit
import com.intuition.szscooter.Place

/** The owner's choices. The password has a file of its own, which backups leave out (res/xml/backup_*.xml). */
internal class RideSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secret = context.getSharedPreferences("battery_password", Context.MODE_PRIVATE)

    val address: String? get() = prefs.getString("address", null)
    val name: String? get() = prefs.getString("name", null)

    fun setBattery(address: String?, name: String?) = prefs.edit {
        putString("address", address)
        putString("name", name)
    }

    var password: String?
        get() = secret.getString("password", null)
        set(value) = secret.edit { putString("password", value) }

    var people: Int
        get() = prefs.getInt("people", 1)
        set(value) = prefs.edit { putInt("people", value) }

    var recordEverything: Boolean
        get() = prefs.getBoolean("record_everything", false)
        set(value) = prefs.edit { putBoolean("record_everything", value) }

    /** Rides kept before the power of each stretch was have been gone through. */
    var powerKept: Boolean
        get() = prefs.getBoolean("powerKept", false)
        set(value) = prefs.edit { putBoolean("powerKept", value) }

    var parking: Place?
        get() = prefs.getString("parking", null)?.split(',')?.let { p ->
            Place(p.getOrNull(0)?.toDoubleOrNull() ?: return@let null, p.getOrNull(1)?.toDoubleOrNull() ?: return@let null,
                p.getOrNull(2)?.toLongOrNull() ?: return@let null)
        }
        set(value) = prefs.edit { putString("parking", value?.run { "$lat,$lon,$timeMs" }) }

    /** Kept per battery: another battery has another label. */
    fun nominalAh(address: String?): Float? = prefs.getFloat("nominal_ah_$address", 0f).takeIf { it > 0f }

    fun setNominalAh(address: String?, ah: Float?) = prefs.edit {
        if (ah != null && ah > 0f) putFloat("nominal_ah_$address", ah) else remove("nominal_ah_$address")
    }

    /** The same, for a battery known only by the letters and digits of its address. */
    fun nominalAhOf(battery: String?): Float? = prefs.all.entries
        .firstOrNull { (key, _) -> key.startsWith("nominal_ah_") && key.removePrefix("nominal_ah_").filter(Char::isLetterOrDigit) == (battery ?: "null") }
        ?.value as? Float

    // About the ride under way, for when the app is stopped in the middle of it.

    var rideSeaLevel: Boolean?
        get() = if (prefs.contains("ride_sea_level")) prefs.getBoolean("ride_sea_level", false) else null
        set(value) = prefs.edit { if (value != null) putBoolean("ride_sea_level", value) else remove("ride_sea_level") }
}
