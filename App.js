/**
 * PDBridgeManager の画面。
 *
 * 通常運用ではブラウザ（Next.js）から localhost API 経由で操作するため、
 * この画面は「初回セットアップ」と「状態・ログ確認」専用です。
 * 画面を開かなくても、サービスは pdabridge://start でも起動できます。
 *
 * @format
 */

import React, {useCallback, useEffect, useRef, useState} from 'react';
import {
  ActivityIndicator,
  Button,
  ScrollView,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import {
  getDevices,
  getLogs,
  getStatus,
  requestBluetoothPermissions,
  startService,
  stopService,
} from './src/bridgeApi';

/**
 * @typedef {import('./src/bridgeApi').BridgeStatus} BridgeStatus
 * @typedef {import('./src/bridgeApi').RegisteredDevice} RegisteredDevice
 */

function formatTransport(device) {
  const t = device.transport || 'auto';
  const flags = [];
  if (device.registered) {
    flags.push('登録済み');
  }
  if (device.bonded) {
    flags.push('ペアリング済み');
  }
  return `${t}${flags.length ? ` / ${flags.join(' / ')}` : ''}`;
}

export default function App() {
  /** @type {BridgeStatus | null} */
  const [status, setStatus] = useState(null);
  /** @type {RegisteredDevice[]} */
  const [devices, setDevices] = useState([]);
  /** @type {string[]} */
  const [logs, setLogs] = useState([]);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const mountedRef = useRef(true);

  const refresh = useCallback(async () => {
    try {
      const [nextStatus, nextDevices, nextLogs] = await Promise.all([
        getStatus(),
        getDevices(),
        getLogs(),
      ]);
      if (!mountedRef.current) {
        return;
      }
      setStatus(nextStatus);
      setDevices(nextDevices);
      setLogs(nextLogs);
    } catch (e) {
      if (mountedRef.current) {
        setNotice(`状態の取得に失敗しました: ${e && e.message ? e.message : e}`);
      }
    }
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    refresh();
    const timer = setInterval(refresh, 3000);
    return () => {
      mountedRef.current = false;
      clearInterval(timer);
    };
  }, [refresh]);

  const handleRequestPermissions = useCallback(async () => {
    setBusy(true);
    setNotice('');
    try {
      const granted = await requestBluetoothPermissions();
      setNotice(
        granted
          ? '権限を取得しました。サービスを開始してください。'
          : '権限が許可されていません。設定からBluetoothの近く権限を許可してください。',
      );
    } catch (e) {
      setNotice(`権限リクエストに失敗しました: ${e && e.message ? e.message : e}`);
    } finally {
      setBusy(false);
      refresh();
    }
  }, [refresh]);

  const handleToggleService = useCallback(async () => {
    setBusy(true);
    setNotice('');
    try {
      if (status && status.serviceRunning) {
        await stopService();
        setNotice('サービスを停止しました。');
      } else {
        await startService();
        setNotice('サービスを開始しました。ブラウザから利用できます。');
      }
    } catch (e) {
      setNotice(`サービスの起動/停止に失敗しました: ${e && e.message ? e.message : e}`);
    } finally {
      setBusy(false);
      refresh();
    }
  }, [refresh, status]);

  const missing =
    status && Array.isArray(status.missingPermissions)
      ? status.missingPermissions
      : [];

  return (
    <ScrollView style={styles.root} contentContainerStyle={styles.body}>
      <Text style={styles.title}>PDA Bluetoothブリッジ</Text>
      <Text style={styles.note}>
        通常はブラウザ側の画面から利用します。この画面は初回セットアップと
        状態確認専用です。
      </Text>

      <View style={styles.card}>
        <Text style={styles.heading}>状態</Text>
        {status === null ? (
          <ActivityIndicator />
        ) : (
          <>
            <Text>サービス: {status.serviceRunning ? '起動中' : '停止中'}</Text>
            <Text>localhost ポート: {status.port}</Text>
            <Text>
              Bluetooth: {status.bluetoothEnabled ? 'ON' : 'OFF（端末設定からONにしてください）'}
            </Text>
            <Text>
              スキャン権限: {status.hasScanPermission ? 'あり' : 'なし'} / 接続権限:{' '}
              {status.hasConnectPermission ? 'あり' : 'なし'}
            </Text>
            {missing.length > 0 ? (
              <Text style={styles.warn}>
                不足している権限: {missing.join(', ')}
              </Text>
            ) : null}
          </>
        )}
        {notice ? <Text style={styles.notice}>{notice}</Text> : null}
        <View style={styles.rowSpacer} />
        <Button
          title="Bluetooth権限をリクエスト"
          onPress={handleRequestPermissions}
          disabled={busy}
        />
        <View style={styles.rowSpacer} />
        <Button
          title={status && status.serviceRunning ? 'サービス停止' : 'サービス開始'}
          onPress={handleToggleService}
          disabled={busy || status === null}
        />
      </View>

      <View style={styles.card}>
        <Text style={styles.heading}>登録済み・ペアリング済み機器</Text>
        {devices.length === 0 ? (
          <Text>(まだありません。ブラウザ側の機器選択から登録します)</Text>
        ) : (
          devices.map(device => (
            <View key={device.address} style={styles.deviceRow}>
              <Text style={styles.deviceName}>
                {device.name || '(名称不明)'} — {formatTransport(device)}
              </Text>
              <Text style={styles.deviceAddress}>{device.address}</Text>
            </View>
          ))
        )}
      </View>

      <View style={styles.card}>
        <Text style={styles.heading}>ログ</Text>
        {logs.length === 0 ? (
          <Text>(ログはまだありません)</Text>
        ) : (
          logs.map((line, index) => (
            <Text key={`${index}-${line}`} style={styles.logLine}>
              {line}
            </Text>
          ))
        )}
      </View>
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  root: {
    flex: 1,
    backgroundColor: '#f2f2f2',
  },
  body: {
    padding: 16,
    paddingBottom: 40,
  },
  title: {
    fontSize: 22,
    fontWeight: 'bold',
    marginBottom: 6,
  },
  note: {
    color: '#555555',
    marginBottom: 16,
  },
  card: {
    backgroundColor: '#ffffff',
    borderRadius: 8,
    padding: 14,
    marginBottom: 14,
  },
  heading: {
    fontSize: 16,
    fontWeight: 'bold',
    marginBottom: 8,
  },
  warn: {
    color: '#b00020',
    marginTop: 6,
  },
  notice: {
    color: '#00695c',
    marginTop: 8,
  },
  rowSpacer: {
    height: 10,
  },
  deviceRow: {
    paddingVertical: 6,
    borderBottomWidth: 1,
    borderBottomColor: '#eeeeee',
  },
  deviceName: {
    fontWeight: '600',
  },
  deviceAddress: {
    color: '#666666',
  },
  logLine: {
    fontFamily: 'monospace',
    fontSize: 11,
    color: '#333333',
    marginBottom: 2,
  },
});
