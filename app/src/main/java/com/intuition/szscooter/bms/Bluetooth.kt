package com.intuition.szscooter.bms

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager

internal object Bluetooth {
    /** Takes what is worth knowing when a battery is not found, for the connection log. */
    var log: ((String) -> Unit)? = null

    fun adapter(context: Context): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    fun isOn(context: Context): Boolean = adapter(context)?.isEnabled == true

    fun mayConnect(context: Context) = granted(context, Manifest.permission.BLUETOOTH_CONNECT)
    fun mayScan(context: Context) = granted(context, Manifest.permission.BLUETOOTH_SCAN)

    /** Connected to this phone already, by any app. Such a battery shows up in no scan, but its connection can be shared. */
    @SuppressLint("MissingPermission")
    fun connected(context: Context): List<BluetoothDevice> = try {
        if (!mayConnect(context)) emptyList()
        else context.getSystemService(BluetoothManager::class.java)?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
