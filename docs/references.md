# 参考資料メモ

このプロジェクトの各コード・APIを実装する際に参照した資料を記録します。

- コード内には出典URLを書きません。
- 実際に参照した資料のみを記載します。
- 公式ドキュメントを優先し、Qiita・Stack Overflow等を参照した場合はタイトル・URL・参照日を残します。

## プロジェクト構成

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| プロジェクト全体 | React Native「Getting Started without a framework」<br>https://reactnative.dev/docs/getting-started-without-a-framework | React Native bare workflow の構成と初期化手順 | 2026-12-17 |
| Androidビルド設定 | React Native「Android & iOS」<br>https://reactnative.dev/docs/set-up-your-environment | Android SDK・JDK・Gradle設定 | 2026-12-17 |

## Android Manifest・権限

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `AndroidManifest.xml` | Android Developers「Bluetooth permissions」<br>https://developer.android.com/develop/connectivity/bluetooth/bt-permissions | Android 12以降の `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT`、`neverForLocation`、旧Android向け権限 | 2026-12-17 |
| `AndroidManifest.xml` | Android Developers「Foreground service types」<br>https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device | `connectedDevice` の宣言に必要な `FOREGROUND_SERVICE_CONNECTED_DEVICE` 権限 | 2026-12-17 |
| `AndroidManifest.xml` | Android Developers「Notification runtime permission」<br>https://developer.android.com/develop/ui/views/notifications/notification-permission | Android 13以降の `POST_NOTIFICATIONS` 権限 | 2026-12-17 |

## ブリッジ基盤

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `BluetoothPermissions.kt` | Android Developers「Request runtime permissions」<br>https://developer.android.com/training/permissions/requesting | `checkSelfPermission` による実行時権限判定 | 2026-12-17 |
| `BridgeLog.kt` | Android Developers「org.json.JSONArray」<br>https://developer.android.com/reference/org/json/JSONArray | ログのJSON配列化 | 2026-12-17 |

## トランスポート

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `SppTransport.kt` | Android Developers「BluetoothSocket」<br>https://developer.android.com/reference/android/bluetooth/BluetoothSocket | RFCOMM接続、入出力ストリーム、切断処理 | 2026-12-17 |
| `SppTransport.kt` | Android Developers「BluetoothAdapter」<br>https://developer.android.com/reference/android/bluetooth/BluetoothAdapter | `getRemoteDevice`、`cancelDiscovery` | 2026-12-17 |
| `BleTransport.kt` | Android Developers「BluetoothGattCallback」<br>https://developer.android.com/reference/android/bluetooth/BluetoothGattCallback | 接続状態変化、サービス探索、characteristic通知・write完了、MTU変更、descriptor write | 2026-12-17 |
| `BleTransport.kt` | Android Developers「BluetoothGatt」<br>https://developer.android.com/reference/android/bluetooth/BluetoothGatt | `connectGatt`、`discoverServices`、`requestMtu`、`writeCharacteristic`、`setCharacteristicNotification`、`writeDescriptor` | 2026-12-17 |
| `BleTransport.kt` | Bluetooth SIG「GATT Descriptor Definitions」<br>https://www.bluetooth.com/specifications/assigned-numbers/ | CCCD (0x2902) のUUIDと通知／インディケート有効化値 | 2026-12-17 |

## Bluetooth操作全般

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `BluetoothCore.kt` | Android Developers「Bluetooth overview」<br>https://developer.android.com/develop/connectivity/bluetooth | アダプタ取得、ペアリング済み一覧、Classic探索 | 2026-12-17 |
| `BluetoothCore.kt` | Android Developers「BluetoothLeScanner」<br>https://developer.android.com/reference/android/bluetooth/le/BluetoothLeScanner | BLEスキャンの開始・停止、ScanCallback | 2026-12-17 |
| `BluetoothCore.kt` | Android Developers「BluetoothDevice」<br>https://developer.android.com/reference/android/bluetooth/BluetoothDevice | `createBond`、`ACTION_FOUND`、`ACTION_BOND_STATE_CHANGED` | 2026-12-17 |

## BLE inspect

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `BleInspector.kt` | Android Developers「BluetoothGatt」<br>https://developer.android.com/reference/android/bluetooth/BluetoothGatt | 一時接続、サービス探索、`getServices`、切断・close | 2026-12-17 |
| `BleInspector.kt` | Android Developers「BluetoothGattCharacteristic」<br>https://developer.android.com/reference/android/bluetooth/BluetoothGattCharacteristic | プロパティ定数（READ / WRITE / NOTIFY / INDICATE等）の判別 | 2026-12-17 |

## セッション・ジョブ管理

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `SessionManager.kt` | Java SE「ConcurrentHashMap」<br>https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html | スレッドセーフなセッション保持と条件付き削除 | 2026-12-17 |
| `JobManager.kt` | Java SE「Executors」<br>https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/concurrent/Executors.html | 単一スレッドによるジョブの直列実行 | 2026-12-17 |
| `JobManager.kt` | Android Developers「Base64」<br>https://developer.android.com/reference/android/util/Base64 | 受信データのBase64エンコード（`NO_WRAP`） | 2026-12-17 |

## HTTPサーバー

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `BridgeHttpServer.kt` | NanoHTTPD GitHub<br>https://github.com/NanoHttpd/nanohttpd | `NanoHTTPD` の起動・リクエスト処理・レスポンス生成 | 2026-12-17 |
| `BridgeHttpServer.kt` | MDN「Access-Control-Allow-Private-Network」<br>https://developer.mozilla.org/en-US/docs/Web/HTTP/Headers/Access-Control-Allow-Private-Network | HTTPSページからlocalhostへアクセスする際のCORS/PNAヘッダー | 2026-12-17 |
| `BridgeHttpServer.kt` | MDN「CORS」<br>https://developer.mozilla.org/en-US/docs/Web/HTTP/CORS | `Access-Control-Allow-*` ヘッダーとOPTIONSプリフライト | 2026-12-17 |

## Foreground Service

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `BridgeService.kt` | Android Developers「Foreground services」<br>https://developer.android.com/develop/background-work/services/fgs | `startForegroundService`、Foreground Serviceのライフサイクル、Android 14での `startForeground` の型指定 | 2026-12-17 |
| `BridgeService.kt` | Android Developers「Create and manage notification channels」<br>https://developer.android.com/develop/ui/views/notifications/channels | 通知チャンネルの作成と常駐通知の表示 | 2026-12-17 |
| `BridgeService.kt` | Android Developers「Service」<br>https://developer.android.com/reference/android/app/Service | `onCreate` / `onStartCommand` / `onDestroy` / `START_NOT_STICKY` | 2026-12-17 |

## HTTP API

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `GET /health` | 既存アプリの仕様（`README.md`） | サービス状態・Bluetooth状態・権限・混雑状況を返すレスポンス項目 | 2026-12-17 |
| `GET /devices`（`/devices/paired`） | Android Developers「BluetoothAdapter.getBondedDevices」<br>https://developer.android.com/reference/android/bluetooth/BluetoothAdapter#getBondedDevices() | OSのペアリング済み機器一覧の取得 | 2026-12-17 |
| `POST /devices/scan` | Android Developers「BluetoothLeScanner.startScan」<br>https://developer.android.com/reference/android/bluetooth/le/BluetoothLeScanner#startScan(java.util.List,android.bluetooth.le.ScanSettings,android.bluetooth.le.ScanCallback) | BLEスキャンとClassic探索を統合した結果の返却設計 | 2026-12-17 |
| `POST /devices/inspect` | Android Developers「BluetoothGatt.discoverServices」<br>https://developer.android.com/reference/android/bluetooth/BluetoothGatt#discoverServices() | GATTサービス・キャラクタリスティクス一覧の取得 | 2026-12-17 |
| `POST /devices/pair` | Android Developers「BluetoothDevice.createBond」<br>https://developer.android.com/reference/android/bluetooth/BluetoothDevice#createBond() | SPPペアリング開始とボンディング状態変化の待機 | 2026-12-17 |
| `GET /jobs/{id}` | 既存アプリの仕様（`README.md`） | ジョブ結果（`running` / `done` / `error`）のポーリング形式 | 2026-12-17 |
| `POST /devices/connect` | Android Developers「BluetoothDevice.connectGatt」<br>https://developer.android.com/reference/android/bluetooth/BluetoothDevice#connectGatt(android.content.Context,boolean,android.bluetooth.BluetoothGattCallback,int) | BLE接続の維持と切断通知の扱い | 2026-12-17 |
| `POST /devices/disconnect` | Android Developers「BluetoothGatt.disconnect」<br>https://developer.android.com/reference/android/bluetooth/BluetoothGatt#disconnect() | 維持セッションの明示的な切断処理 | 2026-12-17 |
| `GET /devices/connected` | 既存アプリの仕様（`README.md`） | 維持中セッション一覧と予期しない切断（`state: "lost"`）の状態表現 | 2026-12-17 |
| `POST /print` | Android Developers「Base64」<br>https://developer.android.com/reference/android/util/Base64 | octet-streamの生データ受信とJSON `dataBase64` のデコード | 2026-12-17 |
| `POST /scale/read` | Android Developers「BluetoothGattCharacteristic」<br>https://developer.android.com/reference/android/bluetooth/BluetoothGattCharacteristic | 通知データの受信と、問い合わせコマンド送信後の応答待ち | 2026-12-17 |
| `POST /shutdown` | Android Developers「Service.stopSelf」<br>https://developer.android.com/reference/android/app/Service#stopSelf() | 応答返却後にサービスを停止する処理 | 2026-12-17 |

## ディープリンク起動

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `LaunchActivity.kt` / `AndroidManifest.xml` | Android Developers「Deep links and intent filters」<br>https://developer.android.com/training/app-links/deep-linking | カスタムスキーム `pdabridge://start` のintent-filterとActivity起動 | 2026-12-17 |
| `AndroidManifest.xml` | Android Developers「Activity theme」<br>https://developer.android.com/guide/topics/manifest/activity-element | 画面を表示しない `Theme.NoDisplay` と `noHistory` | 2026-12-17 |

## React Native ネイティブモジュール

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `BridgeModule.kt` | React Native「Native Modules」<br>https://reactnative.dev/docs/native-modules-android | `ReactContextBaseJavaModule`、`@ReactMethod`、`Promise` によるKotlinネイティブモジュール実装 | 2026-12-17 |
| `BridgeModule.kt` | React Native「Native Modules: Data types」<br>https://reactnative.dev/docs/native-modules-android#argument-types | `WritableMap` / `WritableArray` を使ったJSへの値返却 | 2026-12-17 |
| `BridgePackage.kt` / `MainApplication.kt` | React Native「Native Modules: Register the module」<br>https://reactnative.dev/docs/native-modules-android#register-the-module | `ReactPackage` の作成と `PackageList` への手動登録 | 2026-12-17 |

## React Native 画面・JSラッパー

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `App.js` | React Native「Core Components and APIs」<br>https://reactnative.dev/docs/components-and-apis | `View` / `Text` / `ScrollView` / `Button` / `ActivityIndicator` による画面構成 | 2026-12-17 |
| `App.js` | React「Hooks API Reference」<br>https://react.dev/reference/react/hooks | `useState` / `useEffect` / `useCallback` / `useRef` による状態管理と定期更新 | 2026-12-17 |
| `src/bridgeApi.js` | React Native「PermissionsAndroid」<br>https://reactnative.dev/docs/permissionsandroid | Android実行時権限（Bluetooth・通知・位置情報）の一括リクエスト | 2026-12-17 |
| `src/bridgeApi.js` | React Native「Native Modules」<br>https://reactnative.dev/docs/native-modules-android | `NativeModules.Bridge` 経由のメソッド呼び出しとPromise処理 | 2026-12-17 |

## ドキュメント・ブラウザ側ヘルパー

| 対象 | 参考資料 | 参照した内容 | 参照日 |
| --- | --- | --- | --- |
| `docs/browser-client.example.js` | MDN「Fetch API」<br>https://developer.mozilla.org/en-US/docs/Web/API/Fetch_API | ブラウザからlocalhost APIを呼び出すfetch処理とジョブポーリング | 2026-12-17 |
| `docs/browser-client.example.js` | MDN「CORS」<br>https://developer.mozilla.org/en-US/docs/Web/HTTP/CORS | HTTPSページからlocalhostへのfetch、OPTIONSプリフライト、Private Network Access対応 | 2026-12-17 |

## 移植元

- 既存実装（`main` ブランチの `2babbb8`「接続切断対応」）の仕様・挙動を初期仕様として、AndroidネイティブをKotlinへ移植しました。
- HTTP APIの形式・エラー段階・タイムアウト値・セッション状態などは既存実装を基準にしています。
