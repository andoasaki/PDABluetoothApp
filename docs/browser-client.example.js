/**
 * Webアプリ（Next.js）側でそのまま使えるブリッジクライアントの例です。
 * このファイル自体はアプリには組み込みません。ブラウザ側コードへコピーして使います。
 *
 * 前提: HTTPSページから http://127.0.0.1:8765 へのfetchが通ること
 * （Keyence Enterprise Browserで確認済みの想定で設計しています）。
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
 * 登録済み＋ペアリング済み機器の一覧を取得します。
 * @returns {Promise<Array<Object>>}
 */
export async function listDevices() {
  const res = await fetch(`${BRIDGE_BASE}/devices`);
  const body = await res.json();
  if (!res.ok) {
    throw bridgeError(body, 'devices取得に失敗しました');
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
 * ブラウザで選んだ機器をブリッジ側へ登録します。
 * @param {Object} device {address, name, transport, role, serviceUuid?, writeUuid?, notifyUuid?}
 * @returns {Promise<Object>}
 */
export async function registerDevice(device) {
  const res = await fetch(`${BRIDGE_BASE}/devices/register`, {
    method: 'POST',
    headers: {'Content-Type': 'application/json'},
    body: JSON.stringify(device),
  });
  const body = await res.json();
  if (!res.ok) {
    throw bridgeError(body, '機器登録に失敗しました');
  }
  return body;
}

/**
 * 印刷コマンド（バイナリ）をそのまま送信します。
 * 接続・送信・切断はブリッジ側で行います。
 *
 * @param {string} address 機器アドレス（未指定時は登録済みプリンタ）
 * @param {Uint8Array} bytes Webアプリ側で組み立てた印刷コマンド
 * @param {string} [transport] "spp" | "ble"
 */
export async function printLabel(address, bytes, transport) {
  const jobId = await startJob(`/print?address=${encodeURIComponent(address || '')}`, bytes, {
    raw: true,
    transport,
  });
  return waitJob(jobId);
}

/**
 * 計量器から1回分のデータを読取ります。
 *
 * @param {Object} options
 * @param {string} [options.address]
 * @param {string} [options.transport]
 * @param {Uint8Array} [options.query] 問い合わせコマンド（必要な機種のみ）
 * @param {number} [options.timeoutMs]
 * @param {number} [options.idleMs]
 * @returns {Promise<{dataBase64: string, text: string, bytes: number}>}
 */
export async function readScale(options = {}) {
  const jobId = await startJob('/scale/read', {
    address: options.address,
    transport: options.transport,
    queryBase64: options.query
      ? bytesToBase64(options.query)
      : undefined,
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
    // octet-stream で生バイト列を送ります（base64のオーバーヘッドがありません）
    const url =
      path + (opts.transport ? `&transport=${encodeURIComponent(opts.transport)}` : '');
    response = await fetch(`${BRIDGE_BASE}${url}`, {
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
