package com.pdabluetoothapp.bridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Bluetooth関連の実行時権限判定を共通化したヘルパー。
 * OSバージョンごとに必要な権限が異なるため、判定条件をここに集約します。
 *
 * 呼び出し側では、この判定に加えて各Bluetooth APIの SecurityException も扱います。
 */
object BluetoothPermissions {

    fun hasScan(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(context, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            isGranted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun hasConnect(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return isGranted(context, Manifest.permission.BLUETOOTH_CONNECT)
        }
        return true
    }

    fun hasNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return isGranted(context, Manifest.permission.POST_NOTIFICATIONS)
        }
        return true
    }

    fun hasEssential(context: Context): Boolean = hasScan(context) && hasConnect(context)

    fun missingEssential(context: Context): List<String> {
        val missing = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasScan(context)) missing.add(Manifest.permission.BLUETOOTH_SCAN)
            if (!hasConnect(context)) missing.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (!hasScan(context)) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return missing
    }

    private fun isGranted(context: Context, permission: String): Boolean {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }
}
