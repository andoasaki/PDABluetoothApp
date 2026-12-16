package com.pdabluetoothapp.bridge

/**
 * Bluetooth操作の失敗を「どの段階で失敗したか」付きで表現します。
 * stage の例: permission / scan / connect / discover / send / receive / pair / timeout
 */
class BtException(
    val stage: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
