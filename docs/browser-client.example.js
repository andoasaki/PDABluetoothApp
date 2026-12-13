/**
 * Webアプリ（Next.js）側でそのまま使えるブリッジクライアントの例です。
 * このファイル自体はアプリには組み込みません。ブラウザ側コードへコピーして使います。
 *
 * 前提:
 * - HTTPSページから http://127.0.0.1:8765 へのfetchが通ること
 *   （Keyence Enterprise Browserで確認済みの想定で設計しています）
 * - ブリッジ側は機器設定を保存しません。アドレス／transport／BLE用UUIDは
 *   Web側DBで管理し、毎回のリクエストに同梱します。
 */

const BRIDGE_BASE = 'http://127.0.0.1:8765';

/**
 * サービスが起動しているか確認し、起動していなければdeep linkで起動を試みます。
 * @returns {Promise<boolean>}
 */
export async function ensureBridgeStarted() {
  try {
    const res = await fetch(`${BRIDGE_BASE}/health`, {method: 'GET'});
    if (res.ok) {
      return true;
    }
  } catch (_) {
    // サービス未起動の可能性が高いのでdeep linkで起動します
  }

  // 透明Activity経由でサービスを起動します（画面は表示されません）
  window.location.href = 'pdabridge://start';

  // 起動完了を待ちます
  for (let i = 0; i < 20; i++) {
    await sleep(500);
    try {
      const res = await fetch(`${BRIDGE_BASE}/health`, {method: 'GET'});
      if (res.ok) {
        return true;
      }
    } catch (_) {
      // 次の試行へ
    }
  }
  return false;
}

/**
 * Android側でペアリング済みの機器一覧を取得します。
 * @returns {Promise<Array<Object>>}
 */
export async function listBondedDevices() {
  const res = await fetch(`${BRIDGE_BASE}/devices`);
  const body = await res.json();
  if (!res.ok) {
    throw bridgeError(body, 'ペアリング済み機器の取得に失敗しました');
  }
  return body.devices || [];
}

/**
 * 機器をスキャンして候補一覧を返します（完了まで数秒〜十数秒かかります）。
 * @param {number} [timeoutMs]
 * @returns {Promise<Array<Object>>}
 */
export async function scanDevices(timeoutMs = 8000) {
  const jobId = await startJob('/devices/scan', {timeoutMs});
  const job = await waitJob(jobId);
  return (job.result && job.result.devices) || [];
}

/**
 * BLE機器のGATTプロファイル（サービス／キャラクタリスティクス一覧）を取得します。
 * 結果はブリッジ側に保存されません。Web側でUUIDを選んでDBへ登録してください。
 *
 * @param {string} address
 * @returns {Promise<{address: string, services: Array<Object>}>}
 */
export async function inspectBleProfile(address) {
  const jobId = await startJob('/devices/inspect', {address});
  const job = await waitJob(jobId);
  return job.result;
}

/**
 * inspect結果から、書き込み／通知の候補をWeb側で推定します（初期選択の目安用）。
 * ブリッジ側では推定しません。最終的な選択は画面で確認してください。
 *
 * @param {{services: Array<Object>}} profile
 * @returns {{serviceUuid: string|null, writeUuid: string|null, notifyUuid: string|null}}
 */
export function suggestBleChars(profile) {
  const standard16bit = uuid => /^0000[0-9a-f]{4}-0000-1000-8000-00805f9b34fb$/i.test(uuid);
  let best = null;

  for (const service of (profile && profile.services) || []) {
    let writeUuid = null;
    let notifyUuid = null;
    for (const ch of service.characteristics || []) {
      const props = ch.properties || [];
      if (!writeUuid && (props.includes('write') || props.includes('writeWithoutResponse'))) {
        writeUuid = ch.uuid;
      }
      if (!notifyUuid && (props.includes('notify') || props.includes('indicate'))) {
        notifyUuid = ch.uuid;
      }
    }
    let score = (writeUuid ? 10 : 0) + (notifyUuid ? 6 : 0);
    if (!standard16bit(service.uuid)) {
      score += 3;
    }
    if (score > 0 && (!best || score > best.score)) {
      best = {score, serviceUuid: service.uuid, writeUuid, notifyUuid};
    }
  }

  return best
    ? {serviceUuid: best.serviceUuid, writeUuid: best.writeUuid, notifyUuid: best.notifyUuid}
    : {serviceUuid: null, writeUuid: null, notifyUuid: null};
}

/**
 * （Web側の例）特定した機器設定をDBへ登録します。
 * 実際の保存先API（Next.jsのRoute Handlerなど）はアプリ側で実装してください。
 *
 * @param {Object} device {address, name, transport, kind, lineId, serviceUuid?, writeUuid?, notifyUuid?}
 * @returns {Promise<Object>}
 */
export async function saveDeviceToDb(device) {
  const res = await fetch('/api/bluetooth/devices', {
    method: 'POST',
    headers: {'Content-Type': 'application/json'},
    body: JSON.stringify(device),
  });
  if (!res.ok) {
    throw new Error('機器設定のDB保存に失敗しました');
  }
  return res.json();
}

/**
 * 機器への接続を維持します（メモリ上のみ。ブリッジ側に設定は保存されません）。
 * 既に接続済みの場合はそのまま成功を返します。
 *
 * @param {Object} device DBから取得した機器設定 {address, transport, serviceUuid?, writeUuid?, notifyUuid?}
 * @returns {Promise<Object>} {connected, address, transport, state, connectedAt}
 */
export async function connectDevice(device) {
  const jobId = await startJob('/devices/connect', {
    address: device.address,
    transport: device.transport,
    serviceUuid: device.serviceUuid,
    writeUuid: device.writeUuid,
    notifyUuid: device.notifyUuid,
  });
  const job = await waitJob(jobId);
  return job.result;
}

/**
 * 維持中の接続を切断します。接続が無くても成功として返ります。
 *
 * @param {string} address
 * @returns {Promise<Object>}
 */
export async function disconnectDevice(address) {
  const jobId = await startJob('/devices/disconnect', {address});
  const job = await waitJob(jobId);
  return job.result;
}

/**
 * 維持中セッションの一覧と状態（connected / lost）を取得します。
 * 予期しない切断は lost として残るため、状態ポーリングで検知できます
 * （gattserverdisconnected 相当）。
 *
 * @returns {Promise<Array<Object>>}
 */
export async function listConnectedSessions() {
  const res = await fetch(`${BRIDGE_BASE}/devices/connected`);
  const body = await res.json();
  if (!res.ok) {
    throw bridgeError(body, 'セッション一覧の取得に失敗しました');
  }
  return body.sessions || [];
}

/**
 * セッション状態をポーリングし、予期しない切断（lost）を一度だけ通知します。
 *
 * @param {string} address
 * @param {Object} [options]
 * @param {number} [options.intervalMs] ポーリング間隔（既定1000）
 * @param {(session: Object) => void} [options.onLost]
 * @returns {() => void} 監視停止関数
 */
export function watchSessionState(address, options = {}) {
  const intervalMs = options.intervalMs != null ? options.intervalMs : 1000;
  const onLost = options.onLost;
  const target = String(address).toUpperCase();
  let stopped = false;
  let wasConnected = false;
  let notified = false;

  const notifyLost = session => {
    if (notified || stopped) {
      return;
    }
    notified = true;
    if (onLost) {
      onLost(session);
    }
  };

  (async () => {
    while (!stopped) {
      try {
        const sessions = await listConnectedSessions();
        const session = sessions.find(
          s => String(s.address).toUpperCase() === target,
        );
        if (session && session.state === 'connected') {
          wasConnected = true;
        } else if (session && session.state === 'lost') {
          notifyLost(session);
          break;
        } else if (!session && wasConnected) {
          // 一覧から消えた場合も切断として扱います
          notifyLost({address: target, state: 'lost', reason: 'session removed'});
          break;
        }
      } catch (_) {
        // ポーリング失敗時は次回に委ねます
      }
      await sleep(intervalMs);
    }
  })();

  return () => {
    stopped = true;
  };
}

/**
 * 計量器の接続を維持したまま、通知データをポーリングで受け続けるリーダーです。
 * WebBluetooth版の characteristicvaluechanged + gattserverdisconnected を
 * ポーリングで再現したものです。
 *
 * 使い方:
 *   const reader = startScaleReader(scaleDevice, {
 *     onLine: text => { /* 重量データの解析 *\/ },
 *     onLost: session => { /* 再接続ボタンの表示など *\/ },
 *   });
 *   // 終了するとき:
 *   await reader.stop(); // ポーリング停止 + disconnectDevice()
 *
 * @param {Object} device DBから取得した機器設定（事前に connectDevice 済みであること）
 * @param {Object} [options]
 * @param {Uint8Array} [options.query] 問い合わせコマンド（必要な機種のみ）
 * @param {number} [options.readWaitMs] 1回の読み取り待ち時間（既定3000）
 * @param {number} [options.idleMs] 無受信で打ち切る時間（既定300）
 * @param {(text: string) => void} [options.onData] 受信チャンクごとのコールバック
 * @param {(line: string) => void} [options.onLine] 改行単位のコールバック
 * @param {(info: Object) => void} [options.onLost] 予期しない切断時のコールバック
 * @returns {{stop: () => Promise<void>, done: Promise<void>}}
 */
export function startScaleReader(device, options = {}) {
  let stopped = false;
  let lostNotified = false;
  let textBuffer = '';

  const notifyLost = info => {
    if (lostNotified || stopped) {
      return;
    }
    lostNotified = true;
    if (options.onLost) {
      options.onLost(info);
    }
  };

  const stopWatching = watchSessionState(device.address, {
    intervalMs: 1000,
    onLost: session => notifyLost(session),
  });

  const done = (async () => {
    while (!stopped) {
      try {
        const result = await readScale(device, {
          query: options.query,
          timeoutMs: options.readWaitMs != null ? options.readWaitMs : 3000,
          idleMs: options.idleMs != null ? options.idleMs : 300,
        });
        if (result && result.text) {
          textBuffer += result.text;
          if (options.onData) {
            options.onData(result.text);
          }
          let newlineIndex = textBuffer.indexOf('\n');
          while (newlineIndex >= 0) {
            const line = textBuffer.slice(0, newlineIndex).trim();
            textBuffer = textBuffer.slice(newlineIndex + 1);
            if (line && options.onLine) {
              options.onLine(line);
            }
            newlineIndex = textBuffer.indexOf('\n');
          }
        }
      } catch (e) {
        if (!stopped) {
          notifyLost({
            address: device.address,
            state: 'lost',
            reason: e && e.message ? e.message : String(e),
          });
        }
        break;
      }
      if (!stopped) {
        await sleep(50);
      }
    }
  })();

  return {
    done,
    stop: async () => {
      stopped = true;
      stopWatching();
      await disconnectDevice(device.address).catch(() => {});
      await done.catch(() => {});
    },
  };
}

/**
 * 印刷コマンド（バイナリ）をそのまま送信します。
 * connectDevice() で接続維持中の場合はそのセッションを使い、
 * 接続が無い場合は都度接続・都度切断で送信します。
 *
 * @param {Object} device DBから取得した機器設定 {address, transport, serviceUuid?, writeUuid?, notifyUuid?}
 * @param {Uint8Array} bytes Webアプリ側で組み立てた印刷コマンド
 */
export async function printLabel(device, bytes) {
  const jobId = await startJob('/print', bytes, {raw: true, device});
  const job = await waitJob(jobId);
  return job.result;
}

/**
 * 計量器からデータを読取ります。
 * connectDevice() で維持中の場合は「前回取得以降の新しいデータだけ」を返し、
 * 接続が無い場合は都度接続して1回分を読んで切断します。
 *
 * @param {Object} device DBから取得した機器設定 {address, transport, serviceUuid?, writeUuid?, notifyUuid?}
 * @param {Object} [options]
 * @param {Uint8Array} [options.query] 問い合わせコマンド（必要な機種のみ）
 * @param {number} [options.timeoutMs]
 * @param {number} [options.idleMs]
 * @returns {Promise<{dataBase64: string, text: string, bytes: number}>}
 */
export async function readScale(device, options = {}) {
  const jobId = await startJob('/scale/read', {
    address: device.address,
    transport: device.transport,
    serviceUuid: device.serviceUuid,
    writeUuid: device.writeUuid,
    notifyUuid: device.notifyUuid,
    queryBase64: options.query ? bytesToBase64(options.query) : undefined,
    timeoutMs: options.timeoutMs,
    idleMs: options.idleMs,
  });
  const job = await waitJob(jobId);
  return job.result;
}

// ------------------------------------------------------------------ internal

async function startJob(path, payload, opts) {
  let response;
  if (opts && opts.raw) {
    // octet-stream で生バイト列を送ります（base64のオーバーヘッドがありません）。
    // 機器設定はクエリパラメータで同梱します。
    const params = new URLSearchParams();
    params.set('address', opts.device.address);
    params.set('transport', opts.device.transport);
    if (opts.device.serviceUuid) {
      params.set('serviceUuid', opts.device.serviceUuid);
    }
    if (opts.device.writeUuid) {
      params.set('writeUuid', opts.device.writeUuid);
    }
    if (opts.device.notifyUuid) {
      params.set('notifyUuid', opts.device.notifyUuid);
    }
    response = await fetch(`${BRIDGE_BASE}${path}?${params.toString()}`, {
      method: 'POST',
      headers: {'Content-Type': 'application/octet-stream'},
      body: payload,
    });
  } else {
    response = await fetch(`${BRIDGE_BASE}${path}`, {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify(payload || {}),
    });
  }
  const body = await response.json();
  if (!response.ok || !body.jobId) {
    throw bridgeError(body, 'ジョブの開始に失敗しました');
  }
  return body.jobId;
}

async function waitJob(jobId, timeoutMs = 60000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const res = await fetch(`${BRIDGE_BASE}/jobs/${jobId}`);
    const job = await res.json();
    if (job.status === 'done') {
      return job;
    }
    if (job.status === 'error') {
      const stage = job.error && job.error.stage;
      const message = job.error && job.error.message;
      throw new Error(`ブリッジエラー (${stage || 'unknown'}): ${message || '不明なエラー'}`);
    }
    await sleep(300);
  }
  throw new Error('ブリッジの処理がタイムアウトしました');
}

function bridgeError(body, fallbackMessage) {
  const stage = body && body.error && body.error.stage;
  const message = body && body.error && body.error.message;
  return new Error(`${fallbackMessage} (${stage || 'unknown'}): ${message || '検証してください'}`);
}

function bytesToBase64(bytes) {
  let binary = '';
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

function sleep(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}
