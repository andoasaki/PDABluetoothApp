# PDABluetoothApp（PDA Bluetoothブリッジ）

Keyence **BT-A1000**（Android 14）上のEnterprise Browserから、WebBluetooth非対応ブラウザでも
Bluetooth機器（ラベルプリンタ／計量器）へ通信するためのAndroidアプリです。

- React Native **bare workflow**（Expo Go非対応）、**JavaScript + JSDoc**（TypeScriptなし）
- ブラウザ（Next.js）と `http://127.0.0.1:8765` でHTTP通信し、ネイティブ側でBluetooth接続を実行
- SPP（Classic）とBLEの**両トランスポート**を実装
- 印刷コマンドはWebアプリ側で組み立て、ブリッジは生バイト列をそのまま送受信
- 接続は都度接続・都度切断。常時ストリームは扱いません
- **ブリッジは機器設定を保存しません（stateless）**。アドレス／transport／BLE用UUIDは
  Web側DBで管理し、毎回のリクエストに同梱します

## 使い方（通常運用）

1. Webアプリが起動時に `GET /health` を叩き、応答がなければ `pdabridge://start` を開く
   （透明Activityがサービスを起動して即ブラウザへ戻ります。画面は表示されません）
2. WebアプリがDBから対象機器の設定（ラインごとのプリンタ等）を取得し、都度プリンタを選択
3. `POST /print` / `POST /scale/read` に機器設定を含めて呼ぶだけです

機器を初めて使うときだけ、Web側のセットアップで「スキャン→選択→（BLEならinspectでUUID特定）→ペアリング→DB保存」を行います。

RNの画面は初回セットアップ（Bluetooth権限）と状態・ログ確認専用で、日常運用では開きません。

## セットアップ

### 必要なもの

- Node.js 18以上
- JDK 17
- Android SDK（platform 35、build-tools 35）とAndroid Studio（推奨）

### ビルドとインストール

```bash
npm install
npx react-native run-android        # 接続済み実機へインストール＋起動
# またはrelease APK:
cd android && ./gradlew assembleRelease
# 生成物: android/app/build/outputs/apk/release/app-release.apk
```

> リリース署名は未設定です（テンプレートのdebug署名のまま）。配布前に正式なkeystoreを設定してください。

## HTTP API

ベースURL: `http://127.0.0.1:8765`（ポートはブリッジ内に固定。Web側も同じ固定値に合わせます）

| エンドポイント | 説明 |
| --- | --- |
| `GET /health` | サービス状態・権限・Bluetooth ON/OFF |
| `GET /devices` | Android側のペアリング済み機器一覧 |
| `POST /devices/scan` `{timeoutMs?}` | スキャン開始 → `{jobId}` を返却 |
| `POST /devices/inspect` `{address}` | BLEのGATTプロファイル（サービス／特性UUID一覧）を返却。保存しません |
| `POST /devices/pair` `{address}` | SPPペアリング開始 → `{jobId}` |
| `POST /devices/connect` `{address, transport, serviceUuid?, writeUuid?, notifyUuid?}` | 接続を維持（セッションはメモリ上のみ）→ `{jobId}` |
| `POST /devices/disconnect` `{address}` | 維持中の接続を切断 → `{jobId}` |
| `GET /devices/connected` | 維持中セッション一覧。予期しない切断は `state: "lost"` として残ります |
| `POST /print` | 印刷。`application/octet-stream` の生データ、またはJSON `{address, transport, serviceUuid?, writeUuid?, notifyUuid?, dataBase64}` |
| `POST /scale/read` | 計量器から1回読取。JSON `{address, transport, serviceUuid?, writeUuid?, notifyUuid?, queryBase64?, timeoutMs?, idleMs?}` または octet-stream の問い合わせデータ（クエリパラメータで機器設定を指定） |
| `GET /jobs/{id}` | ジョブ結果 `{status: running\|done\|error, result?, error?}` |
| `POST /shutdown` | サービス停止 |

- スキャン／inspect／ペアリング／接続・切断／印刷／読み取りは時間がかかるためジョブ方式です。`POST` が `{jobId}` を返し、`GET /jobs/{id}` をポーリングして結果を待ちます
- 接続維持（`POST /devices/connect`）を行うと、以後はセッションを使い回します。接続が無い場合は従来どおり都度接続・都度切断です
- 維持中の読み取りは「前回取得以降の新しいデータだけ」を返します（ポーリングで `characteristicvaluechanged` 相当を再現する想定）
- 予期しない切断は `GET /devices/connected` で `state: "lost"` として検知できます（`gattserverdisconnected` 相当）。自動再接続はしません
- 維持中セッションがある機器への `inspect` は、明示的な切断を促すエラーになります
- `address` と `transport`（`"spp"` / `"ble"`）は毎回必須です。BLEの場合は `writeUuid` も必須です（`POST /devices/inspect` で特定した値をWeb側DBで保持します）
- BLEのUUIDはブリッジ側で推定しません。inspect結果からWeb側で選択してDBに保存してください
- エラーは `{error: {stage, message}}`。stage は `permission` / `scan` / `connect` / `discover` / `send` / `receive` / `pair` / `validation` / `disconnected`（維持セッションがLOSTの場合）

ブラウザ側で使うヘルパーの例を [`docs/browser-client.example.js`](docs/browser-client.example.js) に置いています。
前提として「HTTPSページ → localhostへのfetchが通ること」を想定し、CORSと
Private Network Access（`Access-Control-Allow-Private-Network: true`）に対応しています。

## Web側DBの想定スキーマ（例）

ブリッジ側に設定は持ちません。Web側で機器とラインを管理します。

```
lines
  id    UUID（主キー）
  name  表示名（例：ラインA）

bluetooth_devices
  id          UUID（主キー）
  kind        printer / scale
  line_id     lines.id への外部キー（nullable = 共通）
  name        表示名
  address     Bluetoothアドレス
  transport   spp / ble
  serviceUuid / writeUuid / notifyUuid   BLE用（任意）
  queryBase64 / timeoutMs / idleMs       計量器向け（任意）
  enabled
  UNIQUE(address, transport)
```

## 実機での技術検証チェックリスト

### SATO PW208NX（SPP）

- [ ] ペアリング（必要な場合）→ `POST /print` でテストラベルが印刷できるか（POSTリクエストがEnterprise Browserで通るかも併せて確認）

### 計量器（BLE）

- [ ] スキャンで見つかるか
- [ ] `POST /devices/inspect` でサービス／特性UUIDを特定できるか
- [ ] 特定したUUIDで `POST /scale/read` が1件取得できるか（問い合わせコマンドが要る機種かも確認）

### Brother TD-2D（SPP／BLE両対応・予備検証用）

- [ ] SPP／BLEの両方で印刷できるか（BLEはinspectでUUIDを特定してから）

## 設計メモ

- 実際のBluetooth処理とHTTPサーバーはネイティブ（Java）のForeground Service内に保持します。
  RNのJSスレッドに依存しないため、ブラウザ利用中（アプリがバックグラウンド）でも動作します
- ブリッジは設定を永続化しません。Android OSのペアリング情報と実行時権限のみに依存します
- サービスはアイドル5分で自動停止します（固定値）
- Android 14（API 34）向けに `foregroundServiceType="connectedDevice"` で宣言しています
- 権限: `BLUETOOTH_SCAN`（`neverForLocation`）/ `BLUETOOTH_CONNECT` / `POST_NOTIFICATIONS`
- `pdabridge://start`（`LaunchActivity`）は権限不足時のみRN画面を開き、それ以外は無言でサービスを起動します

## 構成

```
App.js / src/bridgeApi.js          RN画面とネイティブモジュール呼び出し（JSDoc付きJS）
android/.../bridge/
  BridgeService.java               Foreground Service（HTTPサーバーのホスト、固定ポート）
  BridgeHttpServer.java            localhost API（NanoHTTPD）
  JobManager.java                  直列ジョブ実行と結果保持
  BluetoothCore.java               スキャン／ペアリング／検証、BLE検査の入口
  BleInspector.java                BLE GATTプロファイルの列挙（保存なし）
  SessionManager.java              維持接続セッション（メモリ上のみ、LOST状態保持）
  SppTransport.java / BleTransport.java / Transport.java
  LaunchActivity.java              pdabridge://start 用の透明Activity
  BridgeModule.java / BridgePackage.java   RN向けモジュール
docs/browser-client.example.js     Webアプリ側ヘルパー例
```
