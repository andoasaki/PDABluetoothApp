package com.pdabluetoothapp.bridge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ブラウザ側で選択・登録された機器を永続化します。
 *
 * 登録情報の形式:
 * {
 *   "address": "AA:BB:CC:DD:EE:FF",
 *   "name": "TD-2120D",
 *   "transport": "spp" | "ble" | "auto",
 *   "role": "printer" | "scale" | "generic",
 *   "serviceUuid": "0000...." (任意, BLE用),
 *   "writeUuid": "0000...."   (任意, BLE用),
 *   "notifyUuid": "0000...."  (任意, BLE用),
 *   "lastUsedAt": 1234567890  (epoch millis)
 * }
 */
public final class DeviceRegistry {

    private static final String PREFS = "bridge_devices";
    private static final String KEY_ITEMS = "items_json";

    private DeviceRegistry() {
    }

    public static synchronized JSONArray loadAll(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_ITEMS, null);
        if (raw == null || raw.isEmpty()) {
            return new JSONArray();
        }
        try {
            return new JSONArray(raw);
        } catch (JSONException e) {
            BridgeLog.add("registry load failed: " + e.getMessage());
            return new JSONArray();
        }
    }

    public static synchronized void saveAll(Context context, JSONArray items) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_ITEMS, items.toString()).apply();
    }

    public static synchronized JSONObject find(Context context, String address) {
        if (address == null) {
            return null;
        }
        String target = normalize(address);
        JSONArray all = loadAll(context);
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item != null && target.equals(normalize(item.optString("address", "")))) {
                return item;
            }
        }
        return null;
    }

    /**
     * アドレスが既存なら更新、なければ追加して保存し、保存後のエントリを返します。
     */
    public static synchronized JSONObject upsert(Context context, JSONObject entry)
            throws JSONException {
        String address = normalize(entry.getString("address"));
        entry.put("address", address);
        if (!entry.has("lastUsedAt")) {
            entry.put("lastUsedAt", System.currentTimeMillis());
        }

        JSONArray all = loadAll(context);
        boolean replaced = false;
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item != null && address.equals(normalize(item.optString("address", "")))) {
                all.put(i, entry);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            all.put(entry);
        }
        saveAll(context, all);
        BridgeLog.add("registry upsert: " + address + " transport=" + entry.optString("transport", "auto"));
        return entry;
    }

    public static synchronized void touchLastUsed(Context context, String address) {
        JSONObject found = find(context, address);
        if (found == null) {
            return;
        }
        try {
            found.put("lastUsedAt", System.currentTimeMillis());
        } catch (JSONException ignored) {
            return;
        }
        JSONArray all = loadAll(context);
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item != null
                    && normalize(address).equals(normalize(item.optString("address", "")))) {
                try {
                    all.put(i, found);
                } catch (JSONException ignored) {
                    // 無視します
                }
                break;
            }
        }
        saveAll(context, all);
    }

    /**
     * 指定ロールで最後に使われた登録機器を返します。無ければnull。
     */
    public static synchronized JSONObject latestByRole(Context context, String role) {
        JSONArray all = loadAll(context);
        JSONObject best = null;
        long bestTime = -1;
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item == null) {
                continue;
            }
            if (role != null && !role.isEmpty()
                    && !role.equals(item.optString("role", "generic"))) {
                continue;
            }
            long t = item.optLong("lastUsedAt", 0);
            if (t > bestTime) {
                bestTime = t;
                best = item;
            }
        }
        return best;
    }

    public static List<JSONObject> toList(JSONArray array) {
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item != null) {
                list.add(item);
            }
        }
        return list;
    }

    public static String normalize(String address) {
        return address == null ? "" : address.trim().toUpperCase(Locale.US);
    }
}
