package com.limelight.shell;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Persists lightweight PS5 DDP wake credentials per host/source ID.
 * Mirrors {@link HostOverridesStore} layout under files/shell/ps_wake.json.
 */
public final class PsWakeStore {
    private static final String STORE_DIR = "shell";
    private static final String STORE_FILE = "ps_wake.json";
    private static final Object LOCK = new Object();

    private static JSONObject cachedAll = null;

    private PsWakeStore() {}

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
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(all.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } catch (Exception ignored) {
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    public static void saveRegistration(
            Context context,
            String sourceId,
            PsWakeClient.RegistrationResult result
    ) {
        if (context == null || sourceId == null || sourceId.isEmpty() || result == null) {
            return;
        }
        synchronized (LOCK) {
            Context appCtx = context.getApplicationContext();
            JSONObject all = loadAllLocked(appCtx);
            try {
                JSONObject obj = new JSONObject();
                obj.put("host", result.host != null ? result.host : "");
                obj.put("nickname", result.nickname != null ? result.nickname : "");
                obj.put("registKeyPlaintext", result.registKeyPlaintext != null ? result.registKeyPlaintext : "");
                obj.put("userCredential", result.userCredential);
                obj.put("rpKeyHex", result.rpKeyHex != null ? result.rpKeyHex : "");
                obj.put("rpKeyType", result.rpKeyType != null ? result.rpKeyType : "");
                obj.put("mac", result.mac != null ? result.mac : "");
                obj.put("accountIdB64", result.accountIdB64 != null ? result.accountIdB64 : "");
                obj.put("registeredAt", result.registeredAt);
                all.put(sourceId, obj);
                saveAllLocked(appCtx, all);
            } catch (Exception ignored) {
            }
        }
    }

    public static PsWakeClient.RegistrationResult getRegistration(Context context, String sourceId) {
        if (context == null || sourceId == null || sourceId.isEmpty()) {
            return null;
        }
        synchronized (LOCK) {
            JSONObject all = loadAllLocked(context.getApplicationContext());
            JSONObject obj = all.optJSONObject(sourceId);
            if (obj == null) {
                return null;
            }
            if (!obj.has("userCredential")) {
                return null;
            }
            long userCred = obj.optLong("userCredential", 0L);
            return new PsWakeClient.RegistrationResult(
                    obj.optString("host", ""),
                    obj.optString("nickname", ""),
                    obj.optString("registKeyPlaintext", ""),
                    userCred,
                    obj.optString("rpKeyHex", ""),
                    obj.optString("rpKeyType", ""),
                    obj.optString("mac", ""),
                    obj.optString("accountIdB64", ""),
                    obj.optLong("registeredAt", 0L)
            );
        }
    }

    public static boolean hasRegistration(Context context, String sourceId) {
        return getRegistration(context, sourceId) != null;
    }

    public static JSONObject listPublicEntries(Context context) {
        JSONObject out = new JSONObject();
        if (context == null) {
            return out;
        }
        synchronized (LOCK) {
            JSONObject all = loadAllLocked(context.getApplicationContext());
            Iterator<String> keys = all.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                JSONObject obj = all.optJSONObject(id);
                if (obj == null || !obj.has("userCredential")) {
                    continue;
                }
                try {
                    JSONObject pub = new JSONObject();
                    pub.put("registered", true);
                    pub.put("canSleep", !obj.optString("rpKeyHex", "").trim().isEmpty());
                    pub.put("host", obj.optString("host", ""));
                    pub.put("nickname", obj.optString("nickname", ""));
                    pub.put("mac", obj.optString("mac", ""));
                    pub.put("registeredAt", obj.optLong("registeredAt", 0L));
                    out.put(id, pub);
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    public static void removeRegistration(Context context, String sourceId) {
        if (context == null || sourceId == null || sourceId.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            Context appCtx = context.getApplicationContext();
            JSONObject all = loadAllLocked(appCtx);
            if (all.remove(sourceId) != null) {
                saveAllLocked(appCtx, all);
            }
        }
    }
}
