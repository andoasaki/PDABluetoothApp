package com.pdabluetoothapp.bridge;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;

/**
 * ブラウザから {@code pdabridge://start} で開かれる透明Activity。
 *
 * 権限が揃っていればサービスを起動して即座にfinishし、ブラウザへ戻ります
 * （Theme.NoDisplay のため画面は表示されません）。
 * 権限が不足している場合に限り、初回セットアップ用にRNのメイン画面を開きます。
 */
public class LaunchActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (!BluetoothPermissions.hasEssential(this)) {
            BridgeLog.add("launch via deep link: permissions missing, opening setup screen");
            Intent intent = new Intent();
            intent.setComponent(
                    new ComponentName(getPackageName(), getPackageName() + ".MainActivity"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            finish();
            return;
        }

        BridgeLog.add("launch via deep link: starting bridge service");
        BridgeService.start(this);
        finish();
    }
}
