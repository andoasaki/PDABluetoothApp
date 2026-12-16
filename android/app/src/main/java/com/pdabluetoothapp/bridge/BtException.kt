package com.pdabluetoothapp.bridge

/**
 * Bluetooth操作の失敗を、失敗した工程（stage）付きで表します。
 * stage: permission / scan / connect / discover / send / receive / pair / validation / disconnected
 */
class BtException(
    val stage: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
