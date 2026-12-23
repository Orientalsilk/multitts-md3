package org.nobody.multitts.cloud.core;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * fix117：自有偏好存储（原宿主默认 SharedPreferences / Z6.o 全局状态的替代）。
 * 以 mt_core/preferences.json 为持久层；API 与 SharedPreferences 类似，但不依赖 Android 上下文。
 */
public final class CorePreferences {

    public static final String FILE = "preferences.json";
    private static final int SCHEMA = 1;

    private final CoreStore store;
    private final LinkedHashMap<String, Object> values = new LinkedHashMap<>();
    private volatile boolean loaded = false;

    public CorePreferences(CoreStore store) {
        this.store = store;
        reload();
    }

    public synchronized void reload() {
        values.clear();
        JSONObject root = store == null ? new JSONObject() : store.load(FILE);
        JSONObject data = root.optJSONObject("data");
        if (data != null) {
            java.util.Iterator<String> it = data.keys();
            while (it.hasNext()) {
                String k = it.next();
                values.put(k, data.opt(k));
            }
        }
        loaded = true;
    }

    public synchronized boolean isLoaded() {
        return loaded;
    }

    public synchronized void flush() {
        if (store == null) return;
        JSONObject root = new JSONObject();
        JSONObject data = new JSONObject();
        try {
            for (Map.Entry<String, Object> e : values.entrySet()) {
                data.put(e.getKey(), e.getValue());
            }
            root.put("schema", SCHEMA);
            root.put("data", data);
        } catch (Throwable ignored) {}
        store.save(FILE, root);
    }

    public synchronized String getString(String key, String def) {
        Object v = values.get(key);
        return v instanceof String ? (String) v : def;
    }

    public synchronized boolean getBoolean(String key, boolean def) {
        Object v = values.get(key);
        return v instanceof Boolean ? (Boolean) v : def;
    }

    public synchronized int getInt(String key, int def) {
        Object v = values.get(key);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    public synchronized long getLong(String key, long def) {
        Object v = values.get(key);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    public synchronized float getFloat(String key, float def) {
        Object v = values.get(key);
        return v instanceof Number ? ((Number) v).floatValue() : def;
    }

    public synchronized void putString(String key, String value) {
        if (key == null) return;
        values.put(key, value == null ? "" : value);
        flush();
    }

    public synchronized void putBoolean(String key, boolean value) {
        if (key == null) return;
        values.put(key, value);
        flush();
    }

    public synchronized void putInt(String key, int value) {
        if (key == null) return;
        values.put(key, value);
        flush();
    }

    public synchronized void putLong(String key, long value) {
        if (key == null) return;
        values.put(key, value);
        flush();
    }

    public synchronized void putFloat(String key, float value) {
        if (key == null) return;
        values.put(key, value);
        flush();
    }

    public synchronized void remove(String key) {
        if (key == null) return;
        if (values.remove(key) != null) flush();
    }

    public synchronized boolean contains(String key) {
        return values.containsKey(key);
    }

    public synchronized int size() {
        return values.size();
    }

    public synchronized Map<String, Object> snapshot() {
        return new LinkedHashMap<>(values);
    }
}