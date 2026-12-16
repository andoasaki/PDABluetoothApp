/**
 * 初回セットアップと状態・ログ確認用の画面です。
 * 日常運用ではブラウザから localhost API を利用します。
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

const REFRESH_INTERVAL_MS = 3000;

export default function App() {
  const [status, setStatus] = useState(null);
  const [devices, setDevices] = useState([]);
  const [logs, setLogs] = useState([]);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const mountedRef = useRef(true);

  const refresh = useCallback(async () => {
    try {
      const [nextStatus, nextDevices, nextLogs] = await Promise.all([
        getStatus(),
        getDevices(),
        getLogs(),
      ]);
      if (!mountedRef.current) return;
      setStatus(nextStatus);
      setDevices(nextDevices);
      setLogs(nextLogs);
    } catch (e) {
      if (mountedRef.current) {
        setMessage(`状態の取得に失敗しました: ${e?.message ?? e}`);
      }
    }
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    refresh();
    const timer = setInterval(refresh, REFRESH_INTERVAL_MS);
    return () => {
      mountedRef.current = false;
      clearInterval(timer);
    };
  }, [refresh]);

  const handlePermissions = useCallback(async () => {
    setBusy(true);
    setMessage('');
    try {
      const granted = await requestBluetoothPermissions();
      setMessage(
        granted
          ? '権限を取得しました。サービスを開始してください。'
          : '権限が許可されていません。Bluetoothの近くのデバイス権限を許可してください。',
      );
    } catch (e) {
      setMessage(`権限リクエストに失敗しました: ${e?.message ?? e}`);
    } finally {
      setBusy(false);
      refresh();
    }
  }, [refresh]);

  const handleServiceToggle = useCallback(async () => {
    setBusy(true);
    setMessage('');
    try {
      if (status?.serviceRunning) {
        await stopService();
        setMessage('サービスを停止しました。');
      } else {
        await startService();
        setMessage('サービスを開始しました。ブラウザから利用できます。');
      }
    } catch (e) {
      setMessage(`サービスの起動/停止に失敗しました: ${e?.message ?? e}`);
    } finally {
      setBusy(false);
      refresh();
    }
  }, [refresh, status]);

  const missing = Array.isArray(status?.missingPermissions)
    ? status.missingPermissions
    : [];

  return (
    <ScrollView contentContainerStyle={styles.container}>
      <Text style={styles.title}>PDA Bluetoothブリッジ</Text>
      {status ? (
        <View style={styles.section}>
          <Text>サービス: {status.serviceRunning ? '起動中' : '停止中'}</Text>
          <Text>ポート: {status.port}</Text>
          <Text>Bluetooth: {status.bluetoothEnabled ? 'ON' : 'OFF'}</Text>
          <Text>維持セッション数: {status.activeSessions ?? 0}</Text>
          <Text>
            権限: スキャン={status.hasScanPermission ? 'OK' : 'NG'} / 接続=
            {status.hasConnectPermission ? 'OK' : 'NG'} / 通知=
            {status.hasNotificationPermission ? 'OK' : 'NG'}
          </Text>
          {missing.length > 0 && <Text>不足権限: {missing.join(', ')}</Text>}
        </View>
      ) : (
        <ActivityIndicator />
      )}
      {message !== '' && <Text style={styles.message}>{message}</Text>}
      <View style={styles.actions}>
        <Button
          title="Bluetooth権限を許可"
          onPress={handlePermissions}
          disabled={busy}
        />
        <Button
          title={status?.serviceRunning ? 'サービスを停止' : 'サービスを開始'}
          onPress={handleServiceToggle}
          disabled={busy || missing.length > 0}
        />
      </View>
      <Text style={styles.heading}>ペアリング済み機器</Text>
      {devices.length === 0 ? (
        <Text>なし</Text>
      ) : (
        devices.map(device => (
          <Text key={device.address}>
            {device.name || '(名称なし)'} {device.address}
          </Text>
        ))
      )}
      <Text style={styles.heading}>ログ</Text>
      {logs.length === 0 ? (
        <Text>なし</Text>
      ) : (
        logs.map((line, index) => <Text key={index}>{line}</Text>)
      )}
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  container: {padding: 16, gap: 12},
  title: {fontSize: 20, fontWeight: 'bold'},
  section: {gap: 4},
  message: {color: '#b00020'},
  actions: {gap: 8},
  heading: {fontSize: 16, fontWeight: 'bold', marginTop: 8},
});
