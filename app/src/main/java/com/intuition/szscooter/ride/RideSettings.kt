package com.intuition.szscooter.ride

import android.content.Context
import androidx.core.content.edit
import com.intuition.szscooter.LastVolts
import com.intuition.szscooter.Place
import com.intuition.szscooter.Vehicle

/** The owner's choices. The password has a file of its own, which backups leave out (res/xml/backup_*.xml). */
internal class RideSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secret = context.getSharedPreferences("battery_password", Context.MODE_PRIVATE)

    /** The one ridden last. */
    var vehicle: Vehicle
        get() = if (prefs.getString("vehicle", null) == "bicycle") Vehicle.BICYCLE else Vehicle.SCOOTER
        set(value) = prefs.edit { putString("vehicle", value.name.lowercase()) }

    /** The scooter came first: its keys carry no name. */
    private fun own(key: String) = if (vehicle == Vehicle.SCOOTER) key else "${key}_bicycle"

    val address: String? get() = prefs.getString("address", null)
    val name: String? get() = prefs.getString("name", null)

    fun setBattery(address: String?, name: String?) = prefs.edit {
        if (address != prefs.getString("address", null)) remove("last_volts")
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

    /** Rides from before the highest power and the voltages were kept have been gone through. */
    var voltsKept: Boolean
        get() = prefs.getBoolean("voltsKept", false)
        set(value) = prefs.edit { putBoolean("voltsKept", value) }

    /** Older rides have the altitude at their start put right. */
    var startsLevelled: Boolean
        get() = prefs.getBoolean("startsLevelled", false)
        set(value) = prefs.edit { putBoolean("startsLevelled", value) }

    /** The last voltages have been looked up in the recordings, from before the app kept them by themselves. */
    var voltsLookedUp: Boolean
        get() = prefs.getBoolean("voltsLookedUp", false)
        set(value) = prefs.edit { putBoolean("voltsLookedUp", value) }

    /** Which way of learning from rides the battery's state comes from. */
    var learnedBy: Int
        get() = prefs.getInt("learnedBy", 0)
        set(value) = prefs.edit { putInt("learnedBy", value) }

    var lastVolts: LastVolts?
        get() = prefs.getString("last_volts", null)?.split(',')?.let { p ->
            LastVolts(p[0].toLongOrNull() ?: return@let null, p.getOrNull(1)?.toFloatOrNull() ?: return@let null,
                p.getOrNull(2)?.toFloatOrNull(), p.getOrNull(3)?.toFloatOrNull())
        }
        set(value) = prefs.edit { putString("last_volts", value?.run { "$timeMs,$pack,$cell,$lowest" }) }

    var parking: Place?
        get() = prefs.getString(own("parking"), null)?.split(',')?.let { p ->
            Place(p.getOrNull(0)?.toDoubleOrNull() ?: return@let null, p.getOrNull(1)?.toDoubleOrNull() ?: return@let null,
                p.getOrNull(2)?.toLongOrNull() ?: return@let null)
        }
        set(value) = prefs.edit { putString(own("parking"), value?.run { "$lat,$lon,$timeMs" }) }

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
        get() = own("ride_sea_level").let { if (prefs.contains(it)) prefs.getBoolean(it, false) else null }
        set(value) = prefs.edit { own("ride_sea_level").let { if (value != null) putBoolean(it, value) else remove(it) } }
}
