package com.pdabluetoothapp.bridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/**
 * Bluetooth関連権限の判定を集約します。
 * 実行時権限のリクエスト自体はRN画面（PermissionsAndroid）かシステムダイアログで行い、
 * ここでは「揃っているかどうか」の判定だけを行います。
 */
public final class BluetoothPermissions {

    private BluetoothPermissions() {
    }

    public static boolean hasScan(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return check(context, Manifest.permission.BLUETOOTH_SCAN);
        }
        return check(context, Manifest.permission.ACCESS_FINE_LOCATION);
    }

    public static boolean hasConnect(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return check(context, Manifest.permission.BLUETOOTH_CONNECT);
        }
        // Android 11以下ではCONNECT権限の概念がない
        return true;
    }

    public static boolean hasNotifications(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return check(context, Manifest.permission.POST_NOTIFICATIONS);
        }
        return true;
    }

    /**
     * サービス起動・Bluetooth操作に必須の権限が揃っているかどうか。
     * 通知権限は必須扱いしません（Android 13+では無くてもサービス自体は起動できます）。
     */
    public static boolean hasEssential(Context context) {
        return hasScan(context) && hasConnect(context);
    }

    /**
     * 不足している必須権限名の一覧を返します。
     */
    public static List<String> missingEssential(Context context) {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasScan(context)) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN);
            }
            if (!hasConnect(context)) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
        } else {
            if (!hasScan(context)) {
                missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
            }
        }
        return missing;
    }

    private static boolean check(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
}
