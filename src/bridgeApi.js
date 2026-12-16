/**
 * ネイティブモジュール "Bridge" を呼び出す薄いラッパーです。
 * 画面はこのモジュール経由でのみネイティブ機能へアクセスします。
 *
 * @format
 */

import {NativeModules, PermissionsAndroid, Platform} from 'react-native';

const Bridge = NativeModules.Bridge;
const DEFAULT_PORT = 8765;

/**
 * @typedef {Object} BridgeStatus
 * @property {boolean} serviceRunning
 * @property {number} port
 * @property {boolean} bluetoothPresent
 * @property {boolean} bluetoothEnabled
 * @property {number} activeSessions
 * @property {boolean} hasScanPermission
 * @property {boolean} hasConnectPermission
 * @property {boolean} hasNotificationPermission
 * @property {string[]} missingPermissions
 */

/**
 * @typedef {Object} BondedDevice
 * @property {string} address
 * @property {string} [name]
 * @property {boolean} bonded
 */

/** @returns {Promise<BridgeStatus>} */
export async function getStatus() {
  if (!Bridge) {
    return {
      serviceRunning: false,
      port: DEFAULT_PORT,
      bluetoothPresent: false,
      bluetoothEnabled: false,
      activeSessions: 0,
      hasScanPermission: false,
      hasConnectPermission: false,
      hasNotificationPermission: false,
      missingPermissions: ['BLUETOOTH_SCAN', 'BLUETOOTH_CONNECT'],
    };
  }
  return Bridge.getStatus();
}

/** @returns {Promise<boolean>} */
export async function startService() {
  if (!Bridge) {
    throw new Error('Bridge native module is not available');
  }
  return Bridge.startService();
}

/** @returns {Promise<boolean>} */
export async function stopService() {
  if (!Bridge) {
    return false;
  }
  return Bridge.stopService();
}

/** @returns {Promise<BondedDevice[]>} */
export async function getDevices() {
  if (!Bridge) {
    return [];
  }
  const parsed = JSON.parse(await Bridge.getBondedDevicesJson());
  return Array.isArray(parsed) ? parsed : [];
}

/** @returns {Promise<string[]>} */
export async function getLogs() {
  if (!Bridge) {
    return [];
  }
  const parsed = JSON.parse(await Bridge.getLogsJson());
  return Array.isArray(parsed) ? parsed : [];
}

/**
 * Bluetooth操作に必要な実行時権限をまとめて要求します。
 * @returns {Promise<boolean>} 必須権限がすべて許可されたか
 */
export async function requestBluetoothPermissions() {
  if (Platform.OS !== 'android') {
    return true;
  }

  const permissions = [];
  const P = PermissionsAndroid.PERMISSIONS;

  if (Platform.Version >= 31) {
    if (P.BLUETOOTH_SCAN) permissions.push(P.BLUETOOTH_SCAN);
    if (P.BLUETOOTH_CONNECT) permissions.push(P.BLUETOOTH_CONNECT);
  } else if (P.ACCESS_FINE_LOCATION) {
    permissions.push(P.ACCESS_FINE_LOCATION);
  }

  if (Platform.Version >= 33 && P.POST_NOTIFICATIONS) {
    permissions.push(P.POST_NOTIFICATIONS);
  }
  if (permissions.length === 0) {
    return true;
  }

  const results = await PermissionsAndroid.requestMultiple(permissions);
  return permissions
    .filter(permission => permission !== P.POST_NOTIFICATIONS)
    .every(permission => results[permission] === 'granted');
}
