package com.pdabluetoothapp.bridge

import com.facebook.react.ReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.uimanager.ViewManager

/**
 * BridgeモジュールをRNアプリへ登録します。
 * MainApplication.kt の PackageList への手動追加で有効になります。
 */
class BridgePackage : ReactPackage {

    override fun createNativeModules(
        reactContext: ReactApplicationContext,
    ): List<NativeModule> {
        val modules = ArrayList<NativeModule>()
        modules.add(BridgeModule(reactContext))
        return modules
    }

    override fun createViewManagers(
        reactContext: ReactApplicationContext,
    ): List<ViewManager<*, *>> {
        return emptyList()
    }
}
