/**
 * ネイティブモジュール "Bridge" への薄いラッパー。
 * 画面はこのモジュール経由でのみネイティブに触ります。
 *
 * @format
 */

import {NativeModules, PermissionsAndroid, Platform} from 'react-native';

/**
 * @typedef {Object} BridgeStatus
 * @property {boolean} serviceRunning サービス起動中かどうか
 * @property {number} port localhost HTTPサーバーのポート
 * @property {boolean} bluetoothEnabled BluetoothがONかどうか
 * @property {boolean} hasScanPermission BLUETOOTH_SCAN権限
 * @property {boolean} hasConnectPermission BLUETOOTH_CONNECT権限
 * @property {boolean} hasNotificationPermission POST_NOTIFICATIONS権限
 * @property {string[]} missingPermissions 不足している必須権限名の一覧
 */

/**
 * @typedef {Object} RegisteredDevice
 * @property {string} address Bluetoothアドレス (例 "AA:BB:CC:DD:EE:FF")
 * @property {string} [name] 機器名
 * @property {string} [transport] "spp" | "ble" | "auto"
 * @property {string} [role] "printer" | "scale" | "generic"
 * @property {boolean} registered アプリに登録済みかどうか
 * @property {boolean} bonded Android側でペアリング済みかどうか
 */

const Bridge = NativeModules.Bridge;

/**
 * @returns {Promise<BridgeStatus>}
 */
export async function getStatus() {
  if (!Bridge) {
    return {
      serviceRunning: false,
      port: 8765,
      bluetoothEnabled: false,
      hasScanPermission: false,
      hasConnectPermission: false,
      hasNotificationPermission: false,
      missingPermissions: ['BLUETOOTH_SCAN', 'BLUETOOTH_CONNECT'],
    };
  }
  return Bridge.getStatus();
}

/**
 * @returns {Promise<boolean>} サービスを開始できたかどうか
 */
export async function startService() {
  if (!Bridge) {
    throw new Error('Bridge native module is not available');
  }
  return Bridge.startService();
}

/**
 * @returns {Promise<boolean>}
 */
export async function stopService() {
  if (!Bridge) {
    return false;
  }
  return Bridge.stopService();
}

/**
 * 登録済み＋ペアリング済み機器を統合した一覧を取得します。
 * ネイティブ側はJSON文字列で返すため、ここでパースします。
 *
 * @returns {Promise<RegisteredDevice[]>}
 */
export async function getDevices() {
  if (!Bridge) {
    return [];
  }
  const jsonText = await Bridge.getDevicesJson();
  const parsed = JSON.parse(jsonText);
  return Array.isArray(parsed) ? parsed : [];
}

/**
 * 最近の内部ログを新しい順で取得します（現場切り分け用）。
 *
 * @returns {Promise<string[]>}
 */
export async function getLogs() {
  if (!Bridge) {
    return [];
  }
  const jsonText = await Bridge.getLogsJson();
  const parsed = JSON.parse(jsonText);
  return Array.isArray(parsed) ? parsed : [];
}

/**
 * Bluetooth関連の実行時権限をまとめて要求します。
 * Android 12未満では位置情報が必要なため、その場合はフォールバックします。
 *
 * @returns {Promise<boolean>} 必須権限がすべて揃ったかどうか
 */
export async function requestBluetoothPermissions() {
  if (Platform.OS !== 'android') {
    return true;
  }

  const permissions = [];
  const P = PermissionsAndroid.PERMISSIONS;

  if (Platform.Version >= 31) {
    if (P.BLUETOOTH_SCAN) {
      permissions.push(P.BLUETOOTH_SCAN);
    }
    if (P.BLUETOOTH_CONNECT) {
      permissions.push(P.BLUETOOTH_CONNECT);
    }
  } else if (P.ACCESS_FINE_LOCATION) {
    // Android 11以下ではClassic探索・BLEスキャンに位置情報権限が必要。
    permissions.push(P.ACCESS_FINE_LOCATION);
  }

  if (Platform.Version >= 33 && P.POST_NOTIFICATIONS) {
    permissions.push(P.POST_NOTIFICATIONS);
  }

  if (permissions.length === 0) {
    return true;
  }

  const results = await PermissionsAndroid.requestMultiple(permissions);
  const denied = permissions.filter(p => results[p] !== 'granted');
  // 通知権限だけが無い場合は必須とは扱いません。
  const essentialDenied = denied.filter(
    p => p !== P.POST_NOTIFICATIONS,
  );
  return essentialDenied.length === 0;
}
