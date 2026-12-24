package com.intuition.szscooter.bms

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager

internal object Bluetooth {
    fun adapter(context: Context): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    fun isOn(context: Context): Boolean = adapter(context)?.isEnabled == true

    fun mayConnect(context: Context) = granted(context, Manifest.permission.BLUETOOTH_CONNECT)
    fun mayScan(context: Context) = granted(context, Manifest.permission.BLUETOOTH_SCAN)

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
