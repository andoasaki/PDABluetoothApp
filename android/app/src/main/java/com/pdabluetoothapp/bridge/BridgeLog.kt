package com.pdabluetoothapp.bridge

import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 現場切り分け用の簡易インメモリログ。
 * RNの設定画面とlocalhost API (GET /health の補助情報) から参照できます。
 */
object BridgeLog {

    private const val MAX_LINES = 300
    private val lines = ArrayDeque<String>()
    private val format = SimpleDateFormat("HH:mm:ss", Locale.JAPAN)

    @Synchronized
    fun add(message: String) {
        val line = "[${format.format(Date())}] $message"
        lines.addLast(line)
        while (lines.size > MAX_LINES) {
            lines.removeFirst()
        }
    }

    /** 新しい順に返します。 */
    @Synchronized
    fun snapshotJson(): JSONArray {
        val out = JSONArray()
        for (line in lines) {
            out.put(line)
        }
        // 新しい順にしたいので逆順へ詰め直します
        val reversed = JSONArray()
        for (i in out.length() - 1 downTo 0) {
            reversed.put(out.optString(i))
        }
        return reversed
    }
}
