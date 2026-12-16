package com.pdabluetoothapp.bridge

import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 現場での切り分け用に、直近のログをメモリ上に保持します。
 */
object BridgeLog {

    private const val MAX_LINES = 300
    private val lines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.JAPAN)

    @Synchronized
    fun add(message: String) {
        lines.addLast("[${timeFormat.format(Date())}] $message")
        while (lines.size > MAX_LINES) {
            lines.removeFirst()
        }
    }

    /** 新しい順のJSON配列を返します。 */
    @Synchronized
    fun snapshotJson(): JSONArray {
        val result = JSONArray()
        val iterator = lines.descendingIterator()
        while (iterator.hasNext()) {
            result.put(iterator.next())
        }
        return result
    }
}
