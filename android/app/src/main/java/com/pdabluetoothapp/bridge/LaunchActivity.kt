package com.pdabluetoothapp.bridge

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle

/**
 * pdabridge://start で起動される透明Activity。
 * 権限が揃っていればBridgeServiceを開始して即終了し、不足時のみメイン画面を開きます。
 */
class LaunchActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!BluetoothPermissions.hasEssential(this)) {
            BridgeLog.add("launch via deep link: permissions missing, opening setup screen")
            startActivity(
                Intent().apply {
                    component = ComponentName(packageName, "$packageName.MainActivity")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            finish()
            return
        }

        BridgeLog.add("launch via deep link: starting bridge service")
        BridgeService.start(this)
        finish()
    }
}
