package com.limelight.shell;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Persists sparse per-host preference overrides keyed by computer UUID.
 * Effective value = hostOverrides[hostUuid][key] ?? globalSharedPreferences[key].
 */
public final class HostOverridesStore {
    private static final String STORE_DIR = "shell";
    private static final String STORE_FILE = "host_overrides.json";
    private static final Object LOCK = new Object();

    private static JSONObject cachedAll = null;

    private HostOverridesStore() {}

    private static File getStoreFile(Context context) {
        File dir = new File(context.getFilesDir(), STORE_DIR);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return new File(dir, STORE_FILE);
    }

    private static JSONObject loadAllLocked(Context context) {
        if (cachedAll != null) {
            return cachedAll;
        }
        File file = getStoreFile(context);
        if (!file.exists()) {
            cachedAll = new JSONObject();
            return cachedAll;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            String raw = out.toString(StandardCharsets.UTF_8.name()).trim();
            cachedAll = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Exception ignored) {
            cachedAll = new JSONObject();
        }
        return cachedAll;
    }

    private static void saveAllLocked(Context context, JSONObject all) {
        File target = getStoreFile(context);
        File tmp = new File(target.getParentFile(), STORE_FILE + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(all.toString().getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Exception ignored) {
            return;
        }
        if (!tmp.renameTo(target)) {
            // Fallback direct overwrite if rename fails on older filesystems
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(all.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } catch (Exception ignored) {
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    public static JSONObject getHostOverrides(Context context, String hostUuid) {
        if (context == null || hostUuid == null || hostUuid.isEmpty()) {
            return new JSONObject();
        }
        synchronized (LOCK) {
            JSONObject all = loadAllLocked(context.getApplicationContext());
            JSONObject host = all.optJSONObject(hostUuid);
            if (host == null) {
                return new JSONObject();
            }
            try {
                return new JSONObject(host.toString());
            } catch (Exception ignored) {
                return new JSONObject();
            }
        }
    }

    public static void setOverride(Context context, String hostUuid, String key, Object value) {
        if (context == null || hostUuid == null || hostUuid.isEmpty() || key == null || key.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            JSONObject all = loadAllLocked(context.getApplicationContext());
            JSONObject host = all.optJSONObject(hostUuid);
            if (host == null) {
                host = new JSONObject();
            }
            try {
                host.put(key, value);
                all.put(hostUuid, host);
                saveAllLocked(context.getApplicationContext(), all);
            } catch (Exception ignored) {
            }
        }
    }

    public static void removeOverride(Context context, String hostUuid, String key) {
        if (context == null || hostUuid == null || hostUuid.isEmpty() || key == null || key.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            JSONObject all = loadAllLocked(context.getApplicationContext());
            JSONObject host = all.optJSONObject(hostUuid);
            if (host == null || !host.has(key)) {
                return;
            }
            host.remove(key);
            if (host.length() == 0) {
                all.remove(hostUuid);
            }
            saveAllLocked(context.getApplicationContext(), all);
        }
    }

    public static void clearHost(Context context, String hostUuid) {
        if (context == null || hostUuid == null || hostUuid.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            JSONObject all = loadAllLocked(context.getApplicationContext());
            if (!all.has(hostUuid)) {
                return;
            }
            all.remove(hostUuid);
            saveAllLocked(context.getApplicationContext(), all);
        }
    }

    public static SharedPreferences wrapPreferences(Context context, SharedPreferences base, String hostUuid) {
        if (context == null || base == null || hostUuid == null || hostUuid.isEmpty()) {
            return base;
        }
        JSONObject overrides = getHostOverrides(context, hostUuid);
        if (overrides.length() == 0) {
            return base;
        }
        Map<String, Object> patch = new LinkedHashMap<>();
        Iterator<String> keys = overrides.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object v = overrides.opt(k);
            if (v != null && v != JSONObject.NULL) {
                patch.put(k, v);
            }
        }
        return patch.isEmpty() ? base : new HostOverlaySharedPreferences(base, patch);
    }

    private static final class HostOverlaySharedPreferences implements SharedPreferences {
        private final SharedPreferences base;
        private final Map<String, Object> patch;

        HostOverlaySharedPreferences(SharedPreferences base, Map<String, Object> patch) {
            this.base = base;
            this.patch = patch;
        }

        @Override
        public Map<String, ?> getAll() {
            Map<String, Object> merged = new LinkedHashMap<>(base.getAll());
            merged.putAll(patch);
            return merged;
        }

        @Override
        public String getString(String key, String defValue) {
            if (patch.containsKey(key)) {
                Object v = patch.get(key);
                return v != null ? String.valueOf(v) : defValue;
            }
            return base.getString(key, defValue);
        }

        @Override
        public Set<String> getStringSet(String key, Set<String> defValues) {
            return base.getStringSet(key, defValues);
        }

        @Override
        public int getInt(String key, int defValue) {
            if (patch.containsKey(key)) {
                Object v = patch.get(key);
                if (v instanceof Number) return ((Number) v).intValue();
                try {
                    return Integer.parseInt(String.valueOf(v));
                } catch (NumberFormatException ignored) {
                    return defValue;
                }
            }
            return base.getInt(key, defValue);
        }

        @Override
        public long getLong(String key, long defValue) {
            if (patch.containsKey(key)) {
                Object v = patch.get(key);
                if (v instanceof Number) return ((Number) v).longValue();
                try {
                    return Long.parseLong(String.valueOf(v));
                } catch (NumberFormatException ignored) {
                    return defValue;
                }
            }
            return base.getLong(key, defValue);
        }

        @Override
        public float getFloat(String key, float defValue) {
            if (patch.containsKey(key)) {
                Object v = patch.get(key);
                if (v instanceof Number) return ((Number) v).floatValue();
                try {
                    return Float.parseFloat(String.valueOf(v));
                } catch (NumberFormatException ignored) {
                    return defValue;
                }
            }
            return base.getFloat(key, defValue);
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            if (patch.containsKey(key)) {
                Object v = patch.get(key);
                if (v instanceof Boolean) return (Boolean) v;
                return Boolean.parseBoolean(String.valueOf(v));
            }
            return base.getBoolean(key, defValue);
        }

        @Override
        public boolean contains(String key) {
            return patch.containsKey(key) || base.contains(key);
        }

        @Override
        public Editor edit() {
            return base.edit();
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
            base.registerOnSharedPreferenceChangeListener(listener);
        }

        @Override
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
            base.unregisterOnSharedPreferenceChangeListener(listener);
        }
    }
}
