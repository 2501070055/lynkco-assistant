package com.lynkco.npatch.cred;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Local store owned by the module app. The Xposed module running inside the
 * target app talks to it through {@link CredentialProvider}.
 */
final class CredStore {
    private static final String PREFS = "lynkco_cred_store";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SESSION = "session_json";
    private static final String KEY_STATUS = "status_json";
    private static final String KEY_UPDATED_AT = "updated_at";
    private static final String KEY_STATUS_AT = "status_at";
    private static final String KEY_GUARD_ENABLED = "kiwi_guard_enabled";
    private static final String KEY_GUARD_SCRIPT = "kiwi_guard_script";
    private static final String KEY_CAPTURE_ENABLED = "capture_requests_enabled";
    private static final String KEY_CAPTURES_AT = "captures_at";
    private static final String CAPTURE_FILE = "captures.jsonl";
    static final int MAX_CAPTURES = 60;
    private static final long MAX_CAPTURE_FILE_BYTES = 512L * 1024L;

    private CredStore() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    static String getSessionJson(Context ctx) {
        return prefs(ctx).getString(KEY_SESSION, "");
    }

    static long getUpdatedAt(Context ctx) {
        return prefs(ctx).getLong(KEY_UPDATED_AT, 0L);
    }

    static String getStatusJson(Context ctx) {
        return prefs(ctx).getString(KEY_STATUS, "");
    }

    static long getStatusAt(Context ctx) {
        return prefs(ctx).getLong(KEY_STATUS_AT, 0L);
    }

    static boolean mergeSession(Context ctx, String incoming) {
        if (incoming == null || incoming.trim().isEmpty()) {
            return false;
        }
        try {
            JSONObject in = new JSONObject(incoming);
            JSONObject merged = new JSONObject();
            String existing = getSessionJson(ctx);
            if (!existing.trim().isEmpty()) {
                try {
                    JSONObject old = new JSONObject(existing);
                    Iterator<String> oit = old.keys();
                    while (oit.hasNext()) {
                        String k = oit.next();
                        merged.put(k, old.opt(k));
                    }
                } catch (Throwable ignored) {
                }
            }
            Iterator<String> it = in.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = in.opt(k);
                if (v == null) {
                    continue;
                }
                if (v instanceof String) {
                    String s = ((String) v).trim();
                    if (s.isEmpty() || "null".equalsIgnoreCase(s)) {
                        continue;
                    }
                }
                merged.put(k, v);
            }
            prefs(ctx).edit()
                    .putString(KEY_SESSION, merged.toString())
                    .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
                    .apply();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static void setStatus(Context ctx, String json) {
        if (json == null) {
            return;
        }
        prefs(ctx).edit()
                .putString(KEY_STATUS, json)
                .putLong(KEY_STATUS_AT, System.currentTimeMillis())
                .apply();
    }

    static void clearSession(Context ctx) {
        prefs(ctx).edit()
                .remove(KEY_SESSION)
                .remove(KEY_UPDATED_AT)
                .apply();
    }

    static boolean isGuardEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_GUARD_ENABLED, true);
    }

    static void setGuardEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_GUARD_ENABLED, enabled).apply();
    }

    /** Custom kiwi_guard.js text; empty string means "use bundled asset". */
    static String getGuardScript(Context ctx) {
        return prefs(ctx).getString(KEY_GUARD_SCRIPT, "");
    }

    static void setGuardScript(Context ctx, String script) {
        if (script == null || script.trim().isEmpty()) {
            prefs(ctx).edit().remove(KEY_GUARD_SCRIPT).apply();
        } else {
            prefs(ctx).edit().putString(KEY_GUARD_SCRIPT, script).apply();
        }
    }

    static void clearGuardScript(Context ctx) {
        prefs(ctx).edit().remove(KEY_GUARD_SCRIPT).apply();
    }

    // ---------------------------------------------------------------------
    // Request capture (OkHttp request / response log)
    // ---------------------------------------------------------------------

    static boolean isRequestCaptureEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_CAPTURE_ENABLED, true);
    }

    static void setRequestCaptureEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_CAPTURE_ENABLED, enabled).apply();
    }

    static long getCapturesAt(Context ctx) {
        return prefs(ctx).getLong(KEY_CAPTURES_AT, 0L);
    }

    static synchronized boolean appendCapture(Context ctx, String json) {
        if (json == null || json.trim().isEmpty()) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject(json);
            File f = captureFile(ctx);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            FileOutputStream fos = new FileOutputStream(f, true);
            try {
                fos.write((obj.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } finally {
                fos.close();
            }
            if (f.length() > MAX_CAPTURE_FILE_BYTES) {
                trimCaptureFileLocked(ctx);
            }
            prefs(ctx).edit().putLong(KEY_CAPTURES_AT, System.currentTimeMillis()).apply();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Newest-first JSON array with at most {@link #MAX_CAPTURES} entries. */
    static synchronized String getCapturesJson(Context ctx) {
        try {
            File f = captureFile(ctx);
            if (!f.isFile()) {
                return "[]";
            }
            List<String> lines = readCaptureLines(f);
            JSONArray arr = new JSONArray();
            for (int i = lines.size() - 1; i >= 0 && arr.length() < MAX_CAPTURES; i--) {
                String ln = lines.get(i).trim();
                if (ln.isEmpty()) {
                    continue;
                }
                try {
                    arr.put(new JSONObject(ln));
                } catch (Throwable ignored) {
                }
            }
            return arr.toString();
        } catch (Throwable t) {
            return "[]";
        }
    }

    static synchronized void clearCaptures(Context ctx) {
        try {
            File f = captureFile(ctx);
            if (f.exists()) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
        prefs(ctx).edit().remove(KEY_CAPTURES_AT).apply();
    }

    private static File captureFile(Context ctx) {
        return new File(ctx.getApplicationContext().getFilesDir(), CAPTURE_FILE);
    }

    private static List<String> readCaptureLines(File f) throws Exception {
        List<String> lines = new ArrayList<>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    lines.add(line);
                }
            }
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return lines;
    }

    private static void trimCaptureFileLocked(Context ctx) {
        try {
            File f = captureFile(ctx);
            List<String> lines = readCaptureLines(f);
            int start = Math.max(0, lines.size() - MAX_CAPTURES);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < lines.size(); i++) {
                sb.append(lines.get(i)).append('\n');
            }
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp, false);
            try {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } finally {
                fos.close();
            }
            if (f.exists()) {
                f.delete();
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }
}
