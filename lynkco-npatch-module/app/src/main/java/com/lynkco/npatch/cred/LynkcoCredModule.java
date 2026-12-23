package com.lynkco.npatch.cred;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * NPatch / LSPosed legacy Xposed module for com.lynkco.customer.
 *
 * Captures the app's UAA / GRIC login credentials from:
 *   - OkHttp requests (token / authorization / x-device-id headers + query params)
 *   - OkHttp responses (centerTokenDto / centerUserInfoDto / accessToken JSON)
 *   - SWUserSessionComponent & UserToken session objects
 * and merges them into lynkco_session.json in the app's external files dir.
 */
public class LynkcoCredModule implements IXposedHookLoadPackage {

    private static final String TARGET_PACKAGE = "com.lynkco.customer";
    private static final String TAG = "LynkcoCred";
    private static final String FILE_NAME = "lynkco_session.json";
    private static final Uri PROVIDER_URI =
            Uri.parse("content://com.lynkco.npatch.cred.creds");

    private static final Pattern UAA_TOKEN_RE =
            Pattern.compile("^bearer[0-9a-fA-F-]{16,}$", Pattern.CASE_INSENSITIVE);

    private static final String[] STRING_KEYS = {
            "uaa_token", "uaa_refresh_token", "uaa_device_id", "account_id",
            "gric_access_token", "gric_refresh_token", "gric_device_id", "gric_user_id"
    };
    private static final String[] LONG_KEYS = {
            "uaa_expire_at", "uaa_refresh_expire_at", "gric_expire_at"
    };

    private static final Object LOCK = new Object();
    /** Fields captured in this process (only overwritten when a new value appears). */
    private static final JSONObject CAPTURED = new JSONObject();
    /** Merged view loaded from disk, written back on every change. */
    private static final JSONObject BASE = new JSONObject();
    private static boolean baseLoaded = false;
    private static volatile Context appContext;
    private static volatile boolean captureEnabled = true;
    private static volatile String cachedVisibleApk = null;
    private static volatile long lastConfigCheck = 0L;
    private static volatile boolean statusPushed = false;
    private static String processName = "?";
    private static String hooksSummary = "";
    private static boolean lateInfoLogged = false;
    private static boolean okHttpInstalled = false;
    private static boolean sessionInstalled = false;
    private static boolean deviceInstalled = false;
    private static volatile boolean lateThreadStarted = false;
    private static volatile boolean dumpStarted = false;
    private static boolean spoofLoggedOnce = false;
    private static boolean logSelfTestDone = false;
    private static boolean isMainProcess = false;
    private static volatile boolean gadgetStarted = false;
    private static final int GADGET_PORT = 27042;
    private static final String GADGET_SCRIPT_NAME = "kiwi_guard.js";
    private static final ThreadLocal<Boolean> IN_LOG_CAPTURE = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static final Set<Object> SEEN_RESPONSES =
            Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());

    // Request capture (OkHttp request / response log)
    private static final int MAX_CAPTURE_BODY = 2048;
    private static final int MAX_CAPTURE_HEADERS = 1500;
    private static final int MAX_CAPTURE_URL = 1600;
    private static final Set<Object> SEEN_CAPTURE =
            Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());
    private static final WeakHashMap<Object, Long> REQUEST_START = new WeakHashMap<>();
    private static final ExecutorService CAPTURE_EXECUTOR =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "LynkcoCapture");
                t.setDaemon(true);
                return t;
            });
    private static volatile boolean requestCaptureEnabled = true;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        processName = lpparam.processName;
        isMainProcess = TARGET_PACKAGE.equals(lpparam.processName);
        log("module loaded in " + lpparam.processName + " / pkg=" + lpparam.packageName);

        hookApplicationContext(cl);
        hookGuardArches(cl);
        hooksSummary = "OkHttp + Session/UserToken + DeviceIdObserver + GuardDiag";

        log("guard hooks installed; waiting for app classloader");
        pushStatusIfPossible();
    }

    // ---------------------------------------------------------------------
    // Kiwi VM guard diagnostics / compatibility shims
    // ---------------------------------------------------------------------

    private static void hookGuardArches(ClassLoader cl) {
        hookApplicationInfoSpoof(cl);
        // hookLogCapture(cl) removed: hooking every android.util.Log call
        // through Xposed caused heavy startup jank / input ANR.
        hookSelfKillGuards(cl);
        hookActivityManagerKill(cl);
        hookExecGuards(cl);
    }

    private static void hookActivityManagerKill(ClassLoader cl) {
        try {
            Class<?> am = Class.forName("android.app.ActivityManager", false, cl);
            XC_MethodHook blockHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length > 0) {
                            String target = String.valueOf(param.args[0]);
                            if (TARGET_PACKAGE.equals(target)) {
                                String msg = "BLOCKED ActivityManager." + param.method.getName()
                                        + "(" + target + ")\n" + stackTrace();
                                log(msg);
                                appendDiag(msg);
                                param.setResult(false);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };
            XposedBridge.hookAllMethods(am, "killBackgroundProcesses", blockHook);
            XposedBridge.hookAllMethods(am, "forceStopPackage", blockHook);
            XposedBridge.hookAllMethods(am, "killProcessesInBackground", blockHook);
            log("hooked ActivityManager kill APIs");
        } catch (Throwable t) {
            log("hook ActivityManager kill APIs failed: " + t);
        }
    }

    private static void hookExecGuards(ClassLoader cl) {
        try {
            Class<?> runtime = Class.forName("java.lang.Runtime", false, cl);
            XposedBridge.hookAllMethods(runtime, "exec", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length == 0) {
                            return;
                        }
                        String cmd = String.valueOf(param.args[0]);
                        if (cmd.contains(TARGET_PACKAGE) || cmd.contains("force-stop")
                                || cmd.contains("kill") || cmd.contains(" am ")) {
                            String msg = "BLOCKED Runtime.exec(" + cmd + ")\n" + stackTrace();
                            log(msg);
                            appendDiag(msg);
                            param.setResult(null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            Class<?> pb = Class.forName("java.lang.ProcessBuilder", false, cl);
            XposedBridge.hookAllMethods(pb, "start", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        String cmd = String.valueOf(param.thisObject);
                        if (cmd.contains(TARGET_PACKAGE) || cmd.contains("force-stop")
                                || cmd.contains("kill")) {
                            String msg = "BLOCKED ProcessBuilder.start(" + cmd + ")\n" + stackTrace();
                            log(msg);
                            appendDiag(msg);
                            param.setResult(null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("hooked Runtime.exec / ProcessBuilder.start");
        } catch (Throwable t) {
            log("hook exec guards failed: " + t);
        }
    }

    private static void hookApplicationInfoSpoof(ClassLoader cl) {
        try {
            Class<?> ctxImpl = Class.forName("android.app.ContextImpl", false, cl);
            XposedBridge.hookAllMethods(ctxImpl, "getApplicationInfo", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof ApplicationInfo)) {
                            return;
                        }
                        ApplicationInfo ai = (ApplicationInfo) r;
                        Context ctx = (Context) param.thisObject;
                        if (!TARGET_PACKAGE.equals(ctx.getPackageName())) {
                            return;
                        }
                        String visible = getVisibleApkPath(ctx);
                        if (!isMeaningful(visible)) {
                            return;
                        }
                        if (visible.equals(ai.sourceDir) && visible.equals(ai.publicSourceDir)) {
                            return;
                        }
                        ApplicationInfo copy = new ApplicationInfo(ai);
                        copy.sourceDir = visible;
                        copy.publicSourceDir = visible;
                        setFieldIfExists(copy, "baseCodePath", visible);
                        setFieldIfExists(copy, "baseResourcePath", visible);
                        setFieldIfExists(copy, "scanSourceDir", visible);
                        setFieldIfExists(copy, "scanPublicSourceDir", visible);
                        param.setResult(copy);
                        if (!spoofLoggedOnce) {
                            spoofLoggedOnce = true;
                            log("spoofed ApplicationInfo sourceDir -> " + visible);
                            appendDiag("spoofed ApplicationInfo sourceDir -> " + visible
                                    + " (was " + ai.sourceDir + ")");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("hook ContextImpl.getApplicationInfo failed: " + t);
        }
    }

    private static String getVisibleApkPath(Context ctx) {
        try {
            String cached = cachedVisibleApk;
            if (cached != null) {
                return cached;
            }
        } catch (Throwable ignored) {
        }
        try {
            ApplicationInfo pmAi = ctx.getPackageManager()
                    .getApplicationInfo(TARGET_PACKAGE, 0);
            if (pmAi != null && isMeaningful(pmAi.sourceDir)
                    && !pmAi.sourceDir.contains("/cache/")) {
                cachedVisibleApk = pmAi.sourceDir;
                return pmAi.sourceDir;
            }
        } catch (Throwable ignored) {
        }
        try {
            String path = ctx.getPackageResourcePath();
            if (isMeaningful(path) && !path.contains("/cache/")) {
                cachedVisibleApk = path;
                return path;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void startDumpThread(Context ctx) {
        if (dumpStarted || ctx == null) {
            return;
        }
        dumpStarted = true;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Thread t = new Thread(() -> {
            try {
                dumpRuntimeArtifacts(appCtx);
            } catch (Throwable e) {
                appendDiag("dumpRuntimeArtifacts failed: " + e);
            }
        }, "LynkcoDump");
        t.setDaemon(true);
        t.start();
    }

    private static void dumpRuntimeArtifacts(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        if (ext == null) {
            ext = ctx.getFilesDir();
        }
        if (ext == null) {
            return;
        }
        File outDir = new File(ext, "dump");
        outDir.mkdirs();
        StringBuilder list = new StringBuilder();
        try {
            File filesDir = ctx.getFilesDir();
            File cacheDir = ctx.getCacheDir();
            File dataDir = new File(ctx.getApplicationInfo().dataDir);
            walkAndCopy(filesDir, outDir, dataDir, list, 0);
            walkAndCopy(cacheDir, outDir, dataDir, list, 0);
            // /proc/self/maps snapshot
            String maps = null;
            try {
                maps = readProcFile("/proc/self/maps");
                if (maps != null) {
                    File mapOut = new File(outDir, "maps.txt");
                    FileOutputStream fos = new FileOutputStream(mapOut, false);
                    try {
                        fos.write(maps.getBytes(StandardCharsets.UTF_8));
                        fos.flush();
                    } finally {
                        fos.close();
                    }
                    list.append("wrote maps.txt len=").append(maps.length()).append('\n');
                }
            } catch (Throwable ignored) {
            }
            if (maps != null) {
                try {
                    dumpNativeLibMemory(outDir, maps, list);
                } catch (Throwable t) {
                    list.append("dumpNativeLibMemory error: ").append(t).append('\n');
                }
            }
        } catch (Throwable t) {
            list.append("dump error: ").append(t).append('\n');
        }
        try {
            FileOutputStream fos = new FileOutputStream(new File(outDir, "list.txt"), false);
            try {
                fos.write(list.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {
        }
        appendDiag("dump completed -> " + outDir.getAbsolutePath());
    }

    private static void walkAndCopy(File dir, File outRoot, File dataDir,
                                    StringBuilder list, int depth) {
        if (dir == null || !dir.exists() || depth > 5) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File f : children) {
            if (f == null) {
                continue;
            }
            String name = f.getName();
            if (f.isDirectory()) {
                // Skip huge irrelevant dirs; keep .jiagu and small dirs.
                if (name.equals("code_cache") && !(dir.getName().equals("files"))) {
                    list.append("[dir-skip] ").append(rel(dataDir, f)).append('\n');
                    continue;
                }
                walkAndCopy(f, outRoot, dataDir, list, depth + 1);
            } else if (f.isFile()) {
                long len = f.length();
                String rel = rel(dataDir, f);
                list.append(len).append('\t').append(rel).append('\n');
                if (len > 0 && len <= 16L * 1024L * 1024L) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    boolean interesting = rel.contains(".jiagu")
                            || lower.endsWith(".dex") || lower.endsWith(".jar")
                            || lower.endsWith(".json") || lower.endsWith(".so")
                            || lower.endsWith(".xml") || lower.endsWith(".dat")
                            || lower.endsWith(".bin") || lower.endsWith(".txt");
                    if (interesting) {
                        try {
                            File target = new File(outRoot, rel);
                            File parent = target.getParentFile();
                            if (parent != null) {
                                parent.mkdirs();
                            }
                            copyFile(f, target);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
    }

    private static String rel(File base, File f) {
        try {
            String b = base.getAbsolutePath();
            String p = f.getAbsolutePath();
            if (p.startsWith(b)) {
                String r = p.substring(b.length());
                if (r.startsWith("/")) {
                    r = r.substring(1);
                }
                return r.replace(':', '_');
            }
        } catch (Throwable ignored) {
        }
        return f.getName();
    }

    private static void copyFile(File src, File dst) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst, false);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void dumpNativeLibMemory(File outDir, String maps, StringBuilder list) {
        String[] libs = {"libKwProtectSDK.so", "libkadp.so", "libkwsdataenc.so", "libmain.so", "libbaiduprotect_sec_jni_co.so"};
        java.io.RandomAccessFile mem = null;
        try {
            mem = new java.io.RandomAccessFile("/proc/self/mem", "r");
        } catch (Throwable t) {
            list.append("open /proc/self/mem failed: ").append(t).append('\n');
            return;
        }
        try {
            String[] lines = maps.split("\n");
            int idx = 0;
            for (String ln : lines) {
                try {
                    if (!ln.contains(" r") && !ln.contains("r-") && !ln.contains("rw") && !ln.contains("r-x")) {
                        continue;
                    }
                    boolean interesting = false;
                    for (String lib : libs) {
                        if (ln.contains(lib)) {
                            interesting = true;
                            break;
                        }
                    }
                    if (!interesting) {
                        continue;
                    }
                    String[] parts = ln.trim().split("\\s+");
                    if (parts.length < 5) {
                        continue;
                    }
                    String[] range = parts[0].split("-");
                    long start = Long.parseLong(range[0], 16);
                    long end = Long.parseLong(range[1], 16);
                    long size = end - start;
                    if (size <= 0 || size > 32L * 1024L * 1024L) {
                        continue;
                    }
                    String perms = parts[1];
                    if (!perms.startsWith("r")) {
                        continue;
                    }
                    byte[] buf = new byte[(int) size];
                    mem.seek(start);
                    int read = 0;
                    while (read < buf.length) {
                        int n = mem.read(buf, read, buf.length - read);
                        if (n <= 0) {
                            break;
                        }
                        read += n;
                    }
                    if (read <= 0) {
                        list.append("mem read 0 at ").append(ln).append('\n');
                        continue;
                    }
                    File out = new File(outDir, "mem_" + (idx++) + "_" + Long.toHexString(start)
                            + "_" + perms.replace('w', 'W').replace('-', '_') + ".bin");
                    FileOutputStream fos = new FileOutputStream(out, false);
                    try {
                        fos.write(buf, 0, read);
                        fos.flush();
                    } finally {
                        fos.close();
                    }
                    int hit = indexOfBytes(buf, "UniverseSec".getBytes(StandardCharsets.UTF_8));
                    list.append("dumped ").append(out.getName()).append(" bytes=").append(read)
                            .append(" line=").append(ln.trim()).append('\n');
                    if (hit >= 0) {
                        list.append("  HIT 'UniverseSec' at offset ").append(Integer.toHexString(hit))
                                .append(" in ").append(out.getName()).append('\n');
                    }
                } catch (Throwable t) {
                    list.append("mem region error: ").append(t).append(" line=").append(ln.trim()).append('\n');
                }
            }
        } catch (Throwable t) {
            list.append("dumpNativeLibMemory loop error: ").append(t).append('\n');
        } finally {
            try {
                mem.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int indexOfBytes(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String sanitizeName(String s) {
        if (s == null) {
            return "x";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 40; i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.toString();
    }

    private static String readProcFile(String path) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(path);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 4 * 1024 * 1024) {
                    break;
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void hookLogCapture(ClassLoader cl) {
        try {
            Class<?> logCls = Class.forName("android.util.Log", false, cl);
            XC_MethodHook hook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    inspectLogArgs(param.args);
                }
            };
            String[] methods = {"println_native", "e", "w", "i", "d", "v", "wtf", "println"};
            for (String name : methods) {
                try {
                    XposedBridge.hookAllMethods(logCls, name, hook);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("hook android.util.Log failed: " + t);
        }
    }

    private static void inspectLogArgs(Object[] args) {
        if (args == null) {
            return;
        }
        if (Boolean.TRUE.equals(IN_LOG_CAPTURE.get())) {
            return;
        }
        boolean match = false;
        try {
            for (Object a : args) {
                if (a instanceof String && ((String) a).contains("UniverseSec")) {
                    match = true;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        if (!match) {
            return;
        }
        IN_LOG_CAPTURE.set(Boolean.TRUE);
        try {
            StringBuilder sb = new StringBuilder("UNIVERSE_LOG args=");
            for (Object a : args) {
                sb.append('[').append(a).append(']');
            }
            sb.append('\n');
            try {
                StackTraceElement[] st = Thread.currentThread().getStackTrace();
                for (StackTraceElement e : st) {
                    sb.append("  at ").append(e).append('\n');
                }
            } catch (Throwable ignored) {
            }
            appendDiag(sb.toString());
            log(sb.toString());
        } finally {
            IN_LOG_CAPTURE.set(Boolean.FALSE);
        }
    }

    private static void hookSelfKillGuards(ClassLoader cl) {
        try {
            Class<?> proc = Class.forName("android.os.Process", false, cl);
            XposedBridge.hookAllMethods(proc, "killProcess", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Integer
                                && ((Integer) param.args[0]) == android.os.Process.myPid()) {
                            String msg = "BLOCKED Process.killProcess(self)\n" + stackTrace();
                            log(msg);
                            appendDiag(msg);
                            param.setResult(null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.hookAllMethods(proc, "sendSignal", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length >= 2
                                && param.args[0] instanceof Integer
                                && ((Integer) param.args[0]) == android.os.Process.myPid()
                                && param.args[1] instanceof Integer
                                && ((Integer) param.args[1]) != 0) {
                            String msg = "BLOCKED Process.sendSignal(self, "
                                    + param.args[1] + ")\n" + stackTrace();
                            log(msg);
                            appendDiag(msg);
                            param.setResult(null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("hook android.os.Process guards failed: " + t);
        }

        try {
            Class<?> runtime = Class.forName("java.lang.Runtime", false, cl);
            XC_MethodHook exitHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    String msg = "BLOCKED Runtime.exit/halt args="
                            + java.util.Arrays.toString(param.args) + "\n" + stackTrace();
                    log(msg);
                    appendDiag(msg);
                    param.setResult(null);
                }
            };
            XposedBridge.hookAllMethods(runtime, "exit", exitHook);
            XposedBridge.hookAllMethods(runtime, "halt", exitHook);
        } catch (Throwable t) {
            log("hook Runtime.exit/halt guards failed: " + t);
        }

        try {
            Class<?> system = Class.forName("java.lang.System", false, cl);
            XposedBridge.hookAllMethods(system, "exit", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    String msg = "BLOCKED System.exit args="
                            + java.util.Arrays.toString(param.args) + "\n" + stackTrace();
                    log(msg);
                    appendDiag(msg);
                    param.setResult(null);
                }
            });
        } catch (Throwable t) {
            log("hook System.exit guard failed: " + t);
        }
    }

    private static String stackTrace() {
        StringBuilder sb = new StringBuilder();
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (int i = 2; i < st.length && i < 40; i++) {
                sb.append("  at ").append(st[i]).append('\n');
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static void setFieldIfExists(Object obj, String name, Object value) {
        try {
            Field f = findField(obj.getClass(), name);
            if (f != null) {
                f.setAccessible(true);
                f.set(obj, value);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void appendDiag(String text) {
        try {
            Context ctx = findContext();
            if (ctx == null) {
                return;
            }
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) {
                dir = ctx.getFilesDir();
            }
            if (dir == null) {
                return;
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, "lynkco_diag.log");
            FileOutputStream fos = new FileOutputStream(f, true);
            try {
                fos.write(("[" + System.currentTimeMillis() + "] " + text + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------
    // Context / lifecycle
    // ---------------------------------------------------------------------

    private static void hookApplicationContext(ClassLoader cl) {
        try {
            Class<?> instrumentation = Class.forName("android.app.Instrumentation", false, cl);
            XposedBridge.hookAllMethods(instrumentation, "callApplicationOnCreate", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Context) {
                            appContext = (Context) param.args[0];
                            tryInstallLateHooks(appContext);
                            startLateHookThread();
                            startFridaGadget(appContext);
                        }
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Context) {
                            appContext = (Context) param.args[0];
                        }
                    } catch (Throwable ignored) {
                    }
                    tryInstallLateHooks(findContext());
                    persist("app_onCreate");
                }
            });
        } catch (Throwable t) {
            log("hook Instrumentation failed: " + t);
        }
    }

    private static void startFridaGadget(Context ctx) {
        // 允许目标包的每个进程（主进程 + :channel 等）各自加载守卫：
        // 实测 :channel 进程也会被 Kiwi UniverseSecNo2 命中（No5 TO）并被杀。
        if (gadgetStarted || ctx == null) {
            return;
        }
        if (processName == null || !processName.startsWith(TARGET_PACKAGE)) {
            return;
        }
        gadgetStarted = true;
        final String pname = processName;
        Thread t = new Thread(() -> {
            try {
                // 读取「LynkCo凭证提取」APP 里保存的守卫配置
                boolean guardEnabled = true;
                String guardScriptOverride = "";
                try {
                    Bundle g = ctx.getContentResolver().call(PROVIDER_URI, "get_config", null, null);
                    if (g != null) {
                        guardEnabled = g.getBoolean("guard_enabled", true);
                        String s = g.getString("guard_script", "");
                        if (s != null) {
                            guardScriptOverride = s;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (!guardEnabled) {
                    appendDiag("gadget: disabled by app config (kiwi_guard_enabled=false)");
                    return;
                }
                File dir = ctx.getCodeCacheDir();
                if (dir == null) {
                    dir = ctx.getCacheDir();
                }
                if (dir == null) {
                    appendDiag("gadget: no writable dir");
                    return;
                }
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                // 每个进程用独立文件名，避免多进程同时写同一文件/互相覆盖
                String suffix = processSuffix(pname);
                File lib = new File(dir, "libgadget" + suffix + ".so");
                File cfg = new File(dir, "libgadget" + suffix + ".config.so");
                File script = new File(dir, "kiwi_guard" + suffix + ".js");
                if (!lib.isFile() || lib.length() < 1000000L) {
                    java.io.InputStream in = openResource("frida/libgadget.so");
                    if (in == null) {
                        appendDiag("gadget: resource frida/libgadget.so not found");
                        return;
                    }
                    try {
                        copyStreamToFile(in, lib);
                    } finally {
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (!guardScriptOverride.trim().isEmpty()) {
                    writeTextFile(script, guardScriptOverride);
                    appendDiag("gadget: using custom kiwi_guard.js from app config len="
                            + guardScriptOverride.length());
                } else {
                    java.io.InputStream sin = openResource("frida/" + GADGET_SCRIPT_NAME);
                    if (sin != null) {
                        try {
                            copyStreamToFile(sin, script);
                        } finally {
                            try {
                                sin.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    } else {
                        appendDiag("gadget: resource frida/" + GADGET_SCRIPT_NAME + " not found");
                    }
                }
                writeTextFile(cfg, buildGadgetConfig(script.getAbsolutePath()));
                appendDiag("gadget: [" + pname + "] loading " + lib.getAbsolutePath()
                        + " size=" + lib.length()
                        + " onLoad=" + script.getAbsolutePath() + " exists=" + script.isFile());
                System.load(lib.getAbsolutePath());
                appendDiag("gadget: [" + pname + "] loaded");
                log("frida gadget loaded");
            } catch (Throwable e) {
                appendDiag("gadget load failed: " + e);
                log("frida gadget load failed: " + e);
            }
        }, "LynkcoGadget");
        t.setDaemon(true);
        t.start();
    }

    private static String processSuffix(String pname) {
        try {
            if (pname == null || pname.equals(TARGET_PACKAGE)) {
                return "";
            }
            String rest = pname.substring(TARGET_PACKAGE.length());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < rest.length() && sb.length() < 20; i++) {
                char c = rest.charAt(i);
                if (Character.isLetterOrDigit(c)) {
                    sb.append(c);
                }
            }
            if (sb.length() == 0) {
                return "_" + Integer.toHexString(Math.abs(pname.hashCode()));
            }
            return "_" + sb;
        } catch (Throwable t) {
            return "_x";
        }
    }

    private static String buildGadgetConfig(String scriptPath) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"interaction\":{\"type\":\"script\",\"path\":\"")
                .append(scriptPath == null ? "" : scriptPath.replace("\\", "\\\\").replace("\"", "\\\""))
                .append("\"},\"log\":{\"level\":\"info\"}}");
        return sb.toString();
    }

    private static java.io.InputStream openResource(String name) {
        try {
            ClassLoader cl = LynkcoCredModule.class.getClassLoader();
            if (cl == null) {
                return null;
            }
            java.io.InputStream in = cl.getResourceAsStream(name);
            if (in != null) {
                return in;
            }
            in = cl.getResourceAsStream("assets/" + name);
            if (in != null) {
                return in;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void copyStreamToFile(java.io.InputStream in, File out) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(out, false);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            fos.flush();
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void writeTextFile(File f, String text) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f, false);
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void startLateHookThread() {
        if (lateThreadStarted) {
            return;
        }
        lateThreadStarted = true;
        Thread t = new Thread(() -> {
            for (int i = 0; i < 60; i++) {
                try {
                    Context ctx = findContext();
                    if (ctx != null) {
                        tryInstallLateHooks(ctx);
                    }
                    if (okHttpInstalled && sessionInstalled && deviceInstalled) {
                        break;
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "LynkcoLateHooks");
        t.setDaemon(true);
        t.start();
    }

    private static boolean classExists(String name, ClassLoader cl) {
        try {
            Class.forName(name, false, cl);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void tryInstallLateHooks(Context ctx) {
        if (ctx == null) {
            return;
        }
        synchronized (LOCK) {
            ClassLoader cl = ctx.getClassLoader();
            if (cl == null) {
                return;
            }
            if (!lateInfoLogged) {
                lateInfoLogged = true;
                StringBuilder sb = new StringBuilder("late classloader=" + cl);
                try {
                    sb.append(" sourceDir=").append(ctx.getApplicationInfo().sourceDir);
                } catch (Throwable ignored) {
                }
                try {
                    sb.append(" resPath=").append(ctx.getPackageResourcePath());
                } catch (Throwable ignored) {
                }
                try {
                    sb.append(" codePath=").append(ctx.getPackageCodePath());
                } catch (Throwable ignored) {
                }
                sb.append(" okhttp=").append(classExists("okhttp3.Request$Builder", cl));
                sb.append(" session=").append(classExists("com.geely.lynkco.weex.core.uc.SWUserSessionComponent", cl));
                log(sb.toString());
                appendDiag(sb.toString());
            }
            // startDumpThread(ctx); // 诊断阶段用；启动时大量文件/内存转储会拖慢主线程，默认关闭
            if (!okHttpInstalled && (classExists("okhttp3.Request$Builder", cl)
                    || classExists("okhttp3.internal.http.RealInterceptorChain", cl))) {
                hookOkHttp(cl);
                okHttpInstalled = true;
                log("late OkHttp hooks installed");
                appendDiag("late OkHttp hooks installed");
            }
            if (!sessionInstalled && classExists("com.geely.lynkco.weex.core.uc.SWUserSessionComponent", cl)) {
                hookSessionClasses(cl);
                sessionInstalled = true;
                log("late Session hooks installed");
                appendDiag("late Session hooks installed");
            }
            if (!deviceInstalled && classExists("com.geely.lynkco.weex.core.push.DeviceIdObserver", cl)) {
                hookDeviceId(cl);
                deviceInstalled = true;
                log("late DeviceId hooks installed");
                appendDiag("late DeviceId hooks installed");
            }
        }
    }

    private static Context findContext() {
        Context ctx = appContext;
        if (ctx != null) {
            return ctx;
        }
        try {
            Class<?> helper = Class.forName("de.robv.android.xposed.AndroidAppHelper");
            Method m = helper.getMethod("currentApplication");
            Object app = m.invoke(null);
            if (app instanceof Context) {
                appContext = (Context) app;
                return appContext;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getMethod("currentApplication");
            Object app = m.invoke(null);
            if (app instanceof Context) {
                appContext = (Context) app;
                return appContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Bridge to the module app UI (CredentialProvider)
    // ---------------------------------------------------------------------

    private static void refreshConfig(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastConfigCheck < 2000L) {
            return;
        }
        lastConfigCheck = now;
        try {
            Context ctx = findContext();
            if (ctx == null) {
                return;
            }
            Bundle res = ctx.getContentResolver().call(PROVIDER_URI, "get_config", null, null);
            if (res != null) {
                if (res.containsKey("enabled")) {
                    captureEnabled = res.getBoolean("enabled", true);
                }
                if (res.containsKey("capture_requests_enabled")) {
                    requestCaptureEnabled = res.getBoolean("capture_requests_enabled", true);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isCaptureEnabled() {
        refreshConfig(false);
        return captureEnabled;
    }

    private static void pushStatusIfPossible() {
        Context ctx = findContext();
        if (ctx == null) {
            return;
        }
        try {
            refreshConfig(true);
            JSONObject status = new JSONObject();
            status.put("loaded", true);
            status.put("process", processName);
            status.put("hooks", hooksSummary);
            status.put("enabled", captureEnabled);
            status.put("time", System.currentTimeMillis());
            Bundle b = new Bundle();
            b.putString("json", status.toString());
            ctx.getContentResolver().call(PROVIDER_URI, "update_status", null, b);
            statusPushed = true;
        } catch (Throwable ignored) {
        }
    }

    private static void pushSessionToProvider(Context ctx, String json) {
        try {
            Bundle b = new Bundle();
            b.putString("json", json);
            ctx.getContentResolver().call(PROVIDER_URI, "put_session", null, b);
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasCapturedCredentialsLocked() {
        try {
            for (String k : STRING_KEYS) {
                if (isMeaningful(CAPTURED.optString(k, ""))) {
                    return true;
                }
            }
            for (String k : LONG_KEYS) {
                if (CAPTURED.optLong(k, 0L) > 0) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ---------------------------------------------------------------------
    // OkHttp hooks
    // ---------------------------------------------------------------------

    private static void hookOkHttp(ClassLoader cl) {
        try {
            Class<?> builder = Class.forName("okhttp3.Request$Builder", false, cl);
            XposedBridge.hookAllMethods(builder, "build", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        processRequest(param.getResult(), "okhttp.build");
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("hook okhttp3.Request$Builder failed: " + t);
        }

        try {
            Class<?> chain = Class.forName("okhttp3.internal.http.RealInterceptorChain", false, cl);
            XC_MethodHook proceedHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object req = findRequestArg(param.args);
                        if (req != null) {
                            processRequest(req, "okhttp.proceed");
                            synchronized (REQUEST_START) {
                                if (!REQUEST_START.containsKey(req)) {
                                    REQUEST_START.put(req, SystemClock.elapsedRealtime());
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object req = findRequestArg(param.args);
                        Object resp = param.getResult();
                        if (resp != null) {
                            processResponse(resp, req, "okhttp.proceed");
                            captureExchange(req, resp, null, "okhttp.proceed");
                        } else {
                            captureExchange(req, null, param.getThrowable(), "okhttp.proceed");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };
            XposedBridge.hookAllMethods(chain, "proceed", proceedHook);
        } catch (Throwable t) {
            log("hook okhttp3 RealInterceptorChain failed: " + t);
        }
    }

    private static Object findRequestArg(Object[] args) {
        if (args == null) {
            return null;
        }
        for (Object a : args) {
            if (a != null && hasClassName(a, "okhttp3.Request")) {
                return a;
            }
        }
        return null;
    }

    private static boolean hasClassName(Object o, String className) {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            if (className.equals(c.getName())) {
                return true;
            }
        }
        return false;
    }

    private static void processRequest(Object request, String source) {
        if (request == null) {
            return;
        }
        String url = callStringNoArg(request, "url");
        if (url == null) {
            url = callStringNoArg(request, "toString");
        }
        if (url == null) {
            return;
        }
        UrlInfo u = parseUrl(url);
        boolean uaaHost = isUaaHost(u.host);
        boolean gricHost = isGricHost(u.host);

        if (uaaHost && u.query != null) {
            Map<String, String> q = parseQuery(u.query);
            String rt = q.get("refreshToken");
            if (rt != null) {
                putString("uaa_refresh_token", rt, source + ":query");
            }
            String did = q.get("deviceId");
            if (did != null && !did.isEmpty()) {
                putString("uaa_device_id", did, source + ":query");
            }
        }

        Object headers = invokeNoArg(request, "headers");
        Map<String, List<String>> hm = headersToMap(headers);
        if (hm == null) {
            return;
        }
        for (Map.Entry<String, List<String>> e : hm.entrySet()) {
            String name = e.getKey();
            List<String> values = e.getValue();
            if (name == null || values == null) {
                continue;
            }
            for (String v : values) {
                try {
                    processHeader(name, v, uaaHost, gricHost, source);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void processHeader(String name, String rawValue,
                                      boolean uaaHost, boolean gricHost, String source) {
        if (rawValue == null) {
            return;
        }
        String value = rawValue.trim();
        if (value.isEmpty() || value.startsWith("LOG STS.")) {
            return;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        String src = source + ":header:" + lower;

        if (lower.equals("token")) {
            if (uaaHost || UAA_TOKEN_RE.matcher(value).matches()) {
                putString("uaa_token", value, src);
            }
            return;
        }

        if (lower.equals("authorization")) {
            String v = value;
            if (v.length() > 7 && v.regionMatches(true, 0, "Bearer ", 0, 7)) {
                v = v.substring(7).trim();
            }
            if (isJwt(v)) {
                handleGricJwt(v, src);
            } else if (UAA_TOKEN_RE.matcher(v).matches() || (uaaHost && v.length() >= 12)) {
                putString("uaa_token", v, src);
            }
            return;
        }

        if (lower.equals("x-device-id") && gricHost && !value.isEmpty()) {
            putString("gric_device_id", value, src);
            return;
        }

        // Fallback: any header value that looks like a LynkCo/GRIC JWT or UAA token.
        if (isJwt(value)) {
            handleGricJwt(value, src);
        } else if (uaaHost && UAA_TOKEN_RE.matcher(value).matches()) {
            putString("uaa_token", value, src);
        }
    }

    private static void processResponse(Object response, Object requestFallback, String source) {
        if (response == null) {
            return;
        }
        synchronized (SEEN_RESPONSES) {
            if (SEEN_RESPONSES.contains(response)) {
                return;
            }
            try {
                SEEN_RESPONSES.add(response);
            } catch (Throwable ignored) {
            }
        }

        Object request = invokeNoArg(response, "request");
        if (request == null) {
            request = requestFallback;
        }
        String url = request != null ? callStringNoArg(request, "url") : null;
        UrlInfo u = url != null ? parseUrl(url) : null;
        boolean uaaHost = u != null && isUaaHost(u.host);
        boolean gricHost = u != null && isGricHost(u.host);
        boolean authUrl = u != null && looksLikeAuthUrl(u);
        if (!uaaHost && !gricHost && !authUrl) {
            return;
        }

        String text = peekResponseBody(response);
        if (text == null) {
            return;
        }
        text = text.trim();
        if (!text.startsWith("{") && !text.startsWith("[")) {
            return;
        }
        JSONObject root;
        try {
            root = new JSONObject(text);
        } catch (Throwable t) {
            return;
        }

        String src = source + ":" + (u != null ? (u.host + (u.path != null ? u.path : "")) : "auth");
        if (uaaHost || authUrl) {
            parseUaaResponse(root, u, src);
        }
        if (gricHost) {
            parseGricResponse(root, src);
        }
    }

    private static String peekResponseBody(Object response) {
        return peekResponseBody(response, 512L * 1024L);
    }

    private static String peekResponseBody(Object response, long maxBytes) {
        try {
            Method peek = response.getClass().getMethod("peekBody", long.class);
            peek.setAccessible(true);
            Object body = peek.invoke(response, maxBytes);
            if (body == null) {
                return null;
            }
            Object s = invokeNoArg(body, "string");
            return s instanceof String ? (String) s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------------
    // Request capture (OkHttp request / response log)
    // ---------------------------------------------------------------------

    private static void captureExchange(Object request, Object response, Throwable error, String source) {
        refreshConfig(false);
        if (!requestCaptureEnabled) {
            return;
        }
        Object key = response != null ? response : error;
        if (key == null) {
            return;
        }
        synchronized (SEEN_CAPTURE) {
            if (SEEN_CAPTURE.contains(key)) {
                return;
            }
            try {
                SEEN_CAPTURE.add(key);
            } catch (Throwable ignored) {
            }
        }
        long duration = -1L;
        if (request != null) {
            synchronized (REQUEST_START) {
                Long started = REQUEST_START.remove(request);
                if (started != null) {
                    duration = Math.max(0L, SystemClock.elapsedRealtime() - started);
                }
            }
        }
        try {
            JSONObject item = new JSONObject();
            item.put("ts", System.currentTimeMillis());
            String url = request != null ? callStringNoArg(request, "url") : null;
            if (url == null && request != null) {
                url = callStringNoArg(request, "toString");
            }
            if (url == null && response != null) {
                Object rq = invokeNoArg(response, "request");
                if (rq != null) {
                    url = callStringNoArg(rq, "url");
                }
            }
            if (url == null) {
                url = "";
            }
            String method = request != null ? callStringNoArg(request, "method") : null;
            if (method == null || method.isEmpty()) {
                method = "GET";
            }
            UrlInfo u = parseUrl(url);
            item.put("method", method);
            item.put("url", truncate(url, MAX_CAPTURE_URL));
            item.put("host", u.host == null ? "" : u.host);
            item.put("path", u.path == null || u.path.isEmpty() ? "/" : truncate(u.path, 300));
            item.put("process", processName == null ? "" : processName);
            if (duration >= 0) {
                item.put("duration_ms", duration);
            }
            if (request != null) {
                Map<String, List<String>> qh = headersToMap(invokeNoArg(request, "headers"));
                item.put("req_headers", truncate(formatHeaders(qh), MAX_CAPTURE_HEADERS));
                item.put("req_body", captureRequestBody(request));
            }
            if (response != null) {
                int code = -1;
                Object codeObj = invokeNoArg(response, "code");
                if (codeObj instanceof Number) {
                    code = ((Number) codeObj).intValue();
                }
                item.put("status", code);
                Map<String, List<String>> rh = headersToMap(invokeNoArg(response, "headers"));
                item.put("resp_headers", truncate(formatHeaders(rh), MAX_CAPTURE_HEADERS));
                String ct = headerValue(rh, "content-type");
                item.put("content_type", ct == null ? "" : truncate(ct, 200));
                if (isTextualContentType(ct)) {
                    String body = peekResponseBody(response, 8192L);
                    if (body != null) {
                        item.put("resp_body", truncate(body, MAX_CAPTURE_BODY));
                    }
                }
            } else {
                item.put("status", 0);
            }
            if (error != null) {
                item.put("error", truncate(String.valueOf(error), 500));
            }
            final String payload = item.toString();
            try {
                CAPTURE_EXECUTOR.execute(() -> pushCaptureToProvider(payload));
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static void pushCaptureToProvider(String json) {
        try {
            Context ctx = findContext();
            if (ctx == null) {
                return;
            }
            Bundle b = new Bundle();
            b.putString("json", json);
            ctx.getContentResolver().call(PROVIDER_URI, "put_capture", null, b);
        } catch (Throwable ignored) {
        }
    }

    private static String formatHeaders(Map<String, List<String>> hm) {
        if (hm == null || hm.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<String>> e : hm.entrySet()) {
            String name = e.getKey();
            List<String> values = e.getValue();
            if (name == null || values == null || name.startsWith(":")) {
                continue;
            }
            for (String v : values) {
                if (v == null) {
                    continue;
                }
                sb.append(name).append(": ").append(v).append('\n');
                if (sb.length() >= MAX_CAPTURE_HEADERS + 256) {
                    return sb.toString().trim();
                }
            }
        }
        return sb.toString().trim();
    }

    private static String headerValue(Map<String, List<String>> headers, String name) {
        if (headers == null || name == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                List<String> vals = e.getValue();
                if (vals != null && !vals.isEmpty()) {
                    return vals.get(0);
                }
            }
        }
        return null;
    }

    private static boolean isTextualContentType(String ct) {
        if (ct == null) {
            return false;
        }
        String s = ct.toLowerCase(Locale.ROOT);
        if (s.contains("event-stream") || s.contains("grpc") || s.contains("websocket")) {
            return false;
        }
        return s.contains("json") || s.contains("xml") || s.contains("javascript")
                || s.contains("x-www-form-urlencoded") || s.contains("graphql")
                || s.startsWith("text/");
    }

    private static String captureRequestBody(Object request) {
        try {
            Object body = invokeNoArg(request, "body");
            if (body == null) {
                return "";
            }
            Object ct = invokeNoArg(body, "contentType");
            String type = ct != null ? String.valueOf(ct) : "";
            if (!isTextualContentType(type)) {
                return "";
            }
            long len = -1L;
            try {
                Method m = findNoArgMethod(body.getClass(), "contentLength");
                if (m != null) {
                    Object r = m.invoke(body);
                    if (r instanceof Number) {
                        len = ((Number) r).longValue();
                    }
                }
            } catch (Throwable ignored) {
            }
            if (len < 0 || len > 8192L) {
                return "";
            }
            try {
                Method oneShot = findNoArgMethod(body.getClass(), "isOneShot");
                if (oneShot != null) {
                    Object r = oneShot.invoke(body);
                    if (Boolean.TRUE.equals(r)) {
                        return "";
                    }
                }
            } catch (Throwable ignored) {
            }
            Method writeTo = null;
            for (Method m : body.getClass().getMethods()) {
                if (m.getName().equals("writeTo") && m.getParameterTypes().length == 1) {
                    writeTo = m;
                    break;
                }
            }
            if (writeTo == null) {
                return "";
            }
            Class<?> bufferCls = Class.forName("okio.Buffer");
            Object buffer = bufferCls.getDeclaredConstructor().newInstance();
            writeTo.setAccessible(true);
            writeTo.invoke(body, buffer);
            Object text = null;
            try {
                Method readString = bufferCls.getMethod("readString", java.nio.charset.Charset.class);
                readString.setAccessible(true);
                text = readString.invoke(buffer, StandardCharsets.UTF_8);
            } catch (Throwable ignored) {
            }
            if (!(text instanceof String)) {
                Method readUtf8 = bufferCls.getMethod("readUtf8");
                readUtf8.setAccessible(true);
                text = readUtf8.invoke(buffer);
            }
            return text instanceof String ? truncate((String) text, MAX_CAPTURE_BODY) : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static Method findNoArgMethod(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        if (s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen) + "…(已截断)";
    }

    // ---------------------------------------------------------------------
    // UAA / GRIC response parsing
    // ---------------------------------------------------------------------

    private static void parseUaaResponse(JSONObject root, UrlInfo u, String src) {
        try {
            JSONObject dto = nestedObject(root, "centerTokenDto", 0);
            if (dto != null) {
                String token = optStringAny(dto, "token", "accessToken");
                if (!token.isEmpty()) {
                    putString("uaa_token", token, src + ":centerTokenDto");
                }
                String refresh = optStringAny(dto, "refreshToken");
                if (!refresh.isEmpty()) {
                    putString("uaa_refresh_token", refresh, src + ":centerTokenDto");
                }
                long exp = optLongAny(dto, "expireAt", "expire_at");
                if (exp > 0) {
                    putLong("uaa_expire_at", exp, src + ":centerTokenDto");
                }
                long rexp = optLongAny(dto, "refreshExpireAt", "refresh_expire_at");
                if (rexp > 0) {
                    putLong("uaa_refresh_expire_at", rexp, src + ":centerTokenDto");
                }
            }

            JSONObject info = nestedObject(root, "centerUserInfoDto", 0);
            if (info != null) {
                String id = optStringAny(info, "id", "userId", "accountId");
                if (looksLikeAccountId(id)) {
                    putString("account_id", id, src + ":centerUserInfoDto");
                }
                String deviceId = optStringAny(info, "deviceId", "device_id");
                if (!deviceId.isEmpty()) {
                    putString("uaa_device_id", deviceId, src + ":centerUserInfoDto");
                }
            }

            JSONObject data = root.optJSONObject("data");
            if (data != null) {
                if (u != null && u.path != null && u.path.contains("/auth/user/info")) {
                    String id = optStringAny(data, "id", "userId");
                    if (looksLikeAccountId(id)) {
                        putString("account_id", id, src + ":user/info");
                    }
                    String deviceId = optStringAny(data, "deviceId", "device_id");
                    if (!deviceId.isEmpty()) {
                        putString("uaa_device_id", deviceId, src + ":user/info");
                    }
                }
                if (dto == null) {
                    String token = optStringAny(data, "token", "accessToken");
                    if (!token.isEmpty() && (UAA_TOKEN_RE.matcher(token).matches() || token.length() > 24)) {
                        putString("uaa_token", token, src + ":data");
                    }
                    String refresh = optStringAny(data, "refreshToken");
                    if (!refresh.isEmpty()) {
                        putString("uaa_refresh_token", refresh, src + ":data");
                    }
                    String deviceId = optStringAny(data, "deviceId", "device_id");
                    if (!deviceId.isEmpty()) {
                        putString("uaa_device_id", deviceId, src + ":data");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void parseGricResponse(JSONObject root, String src) {
        try {
            JSONObject tokenObj = objectContainingKey(root, "accessToken", 0);
            if (tokenObj == null) {
                return;
            }
            String access = optStringAny(tokenObj, "accessToken");
            if (access.isEmpty() || (!access.startsWith("eyJ") && access.length() < 40)) {
                return;
            }
            putString("gric_access_token", access, src + ":accessToken");
            String refresh = optStringAny(tokenObj, "refreshToken");
            if (!refresh.isEmpty()) {
                putString("gric_refresh_token", refresh, src + ":refreshToken");
            }
            long exp = optLongAny(tokenObj, "accessExpiresTimestamp", "accessExpiresAt",
                    "accessExpireAt", "expireAt", "expiresTimestamp");
            if (exp > 0) {
                putLong("gric_expire_at", normalizeEpochMillis(exp), src + ":accessExpiresTimestamp");
            }
            handleGricJwt(access, src + ":accessToken");
            if (isJwt(refresh)) {
                updateGricIdentityFromJwt(refresh, src + ":refreshToken");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void handleGricJwt(String jwt, String source) {
        JSONObject payload = decodeJwtPayload(jwt);
        if (payload == null) {
            return;
        }
        String typ = payload.optString("typ", "");
        String aud = payload.optString("aud", "");
        String iss = payload.optString("iss", "");
        boolean gricLike = "Refresh".equalsIgnoreCase(typ)
                || "Access".equalsIgnoreCase(typ)
                || "auth_client_lynkco_phone".equals(aud)
                || iss.toLowerCase(Locale.ROOT).contains("gric")
                || (payload.has("userId") && payload.has("deviceId") && payload.has("sid"));
        if (!gricLike) {
            return;
        }
        if ("Refresh".equalsIgnoreCase(typ)) {
            putString("gric_refresh_token", jwt, source);
        } else {
            putString("gric_access_token", jwt, source);
            long exp = payload.optLong("exp", 0L);
            if (exp > 0) {
                putLong("gric_expire_at", exp * 1000L, source);
            }
        }
        updateGricIdentity(payload, source);
    }

    private static void updateGricIdentityFromJwt(String jwt, String source) {
        JSONObject payload = decodeJwtPayload(jwt);
        if (payload != null) {
            updateGricIdentity(payload, source);
        }
    }

    private static void updateGricIdentity(JSONObject payload, String source) {
        try {
            String deviceId = payload.optString("deviceId", "");
            if (isMeaningful(deviceId)) {
                putString("gric_device_id", deviceId, source);
            }
            String userId = payload.optString("userId", "");
            if (isMeaningful(userId)) {
                putString("gric_user_id", userId, source);
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject decodeJwtPayload(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length < 2 || parts[1].isEmpty()) {
                return null;
            }
            byte[] decoded = Base64.getUrlDecoder().decode(parts[1]);
            return new JSONObject(new String(decoded, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------------
    // Session component / UserToken hooks
    // ---------------------------------------------------------------------

    private static void hookSessionClasses(ClassLoader cl) {
        Class<?> userToken = loadClass("com.geely.lynkco.weex.core.uc.UserToken", cl);
        if (userToken != null) {
            try {
                XposedBridge.hookAllConstructors(userToken, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        captureUserToken(param.thisObject, "UserToken.<init>");
                    }
                });
            } catch (Throwable t) {
                log("hook UserToken.<init> failed: " + t);
            }
            hookAll(userToken, "setAccessToken", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    captureUserToken(param.thisObject, "UserToken.setAccessToken");
                }
            });
            hookAll(userToken, "setRefreshToken", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    captureUserToken(param.thisObject, "UserToken.setRefreshToken");
                }
            });
        }

        Class<?> session = loadClass("com.geely.lynkco.weex.core.uc.SWUserSessionComponent", cl);
        if (session == null) {
            return;
        }
        XC_MethodHook tokenResultHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                captureUserToken(param.getResult(), "session.tokenResult");
            }
        };
        hookAll(session, "getTokenEntity", tokenResultHook);
        hookAll(session, "readToken", tokenResultHook);

        hookAll(session, "getToken", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.getResult() instanceof String) {
                    putString("uaa_token", (String) param.getResult(), "session.getToken");
                }
            }
        });

        hookAll(session, "getUserInfo", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.getResult() instanceof String) {
                    parseUserDataJson((String) param.getResult(), "session.getUserInfo");
                }
            }
        });

        XC_MethodHook argsHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    captureArgs(param.args, "session.args");
                } catch (Throwable ignored) {
                }
            }
        };
        hookAll(session, "login", argsHook);
        hookAll(session, "refreshToken", argsHook);
        hookAll(session, "saveToken", argsHook);
        hookAll(session, "saveUserInfo", argsHook);
    }

    private static void hookDeviceId(ClassLoader cl) {
        Class<?> observer = loadClass("com.geely.lynkco.weex.core.push.DeviceIdObserver", cl);
        if (observer != null) {
            hookDeviceIdGetter(observer);
            Class<?> companion = loadClass("com.geely.lynkco.weex.core.push.DeviceIdObserver$Companion", cl);
            if (companion != null) {
                hookDeviceIdGetter(companion);
            }
        }
    }

    private static void hookDeviceIdGetter(Class<?> clazz) {
        hookAll(clazz, "getDeviceId", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.getResult() instanceof String) {
                    String v = ((String) param.getResult()).trim();
                    if (isMeaningful(v)) {
                        putString("uaa_device_id", v, "DeviceIdObserver.getDeviceId");
                    }
                }
            }
        });
    }

    private static void captureArgs(Object[] args, String source) {
        if (args == null) {
            return;
        }
        for (Object a : args) {
            if (a == null) {
                continue;
            }
            if (isUserTokenLike(a)) {
                captureUserToken(a, source);
            } else if (a instanceof String) {
                String s = ((String) a).trim();
                if (s.startsWith("{") && s.endsWith("}")) {
                    parseUserDataJson(s, source);
                }
            } else if (a instanceof Map || a instanceof JSONObject) {
                captureUserInfoObject(a, source);
            } else {
                captureUserInfoObject(a, source);
            }
        }
    }

    private static boolean isUserTokenLike(Object o) {
        if (o == null) {
            return false;
        }
        if ("com.geely.lynkco.weex.core.uc.UserToken".equals(o.getClass().getName())) {
            return true;
        }
        return stringFieldOrGetter(o, "accessToken", "getAccessToken") != null
                && stringFieldOrGetter(o, "refreshToken", "getRefreshToken") != null;
    }

    private static void captureUserToken(Object obj, String source) {
        if (obj == null) {
            return;
        }
        String access = stringFieldOrGetter(obj, "accessToken", "getAccessToken");
        if (isMeaningful(access)) {
            putString("uaa_token", access.trim(), source + ":accessToken");
        }
        String refresh = stringFieldOrGetter(obj, "refreshToken", "getRefreshToken");
        if (isMeaningful(refresh)) {
            putString("uaa_refresh_token", refresh.trim(), source + ":refreshToken");
        }
    }

    private static String stringFieldOrGetter(Object obj, String fieldName, String getterName) {
        if (obj == null) {
            return null;
        }
        try {
            Field f = findField(obj.getClass(), fieldName);
            if (f != null) {
                f.setAccessible(true);
                Object v = f.get(obj);
                if (v instanceof String) {
                    return (String) v;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Method m = obj.getClass().getMethod(getterName);
            m.setAccessible(true);
            Object v = m.invoke(obj);
            if (v instanceof String) {
                return (String) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field findField(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static void captureUserInfoObject(Object obj, String source) {
        if (obj == null) {
            return;
        }
        if (obj instanceof JSONObject) {
            JSONObject jo = (JSONObject) obj;
            Iterator<String> it = jo.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = jo.opt(k);
                if (v instanceof String || v instanceof Number) {
                    handleUserField(k.toLowerCase(Locale.ROOT), String.valueOf(v), source);
                }
            }
            return;
        }
        if (obj instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) obj).entrySet()) {
                if (e.getKey() == null) {
                    continue;
                }
                Object v = e.getValue();
                if (v instanceof String || v instanceof Number) {
                    handleUserField(String.valueOf(e.getKey()).toLowerCase(Locale.ROOT),
                            String.valueOf(v), source);
                }
            }
            return;
        }
        try {
            for (Method m : obj.getClass().getMethods()) {
                if (m.getParameterTypes().length != 0 || !m.getName().startsWith("get")
                        || m.getName().equals("getClass")) {
                    continue;
                }
                String key = m.getName().substring(3).toLowerCase(Locale.ROOT);
                if (!(key.equals("id") || key.equals("accountid") || key.equals("deviceid"))) {
                    continue;
                }
                try {
                    Object v = m.invoke(obj);
                    if (v != null) {
                        handleUserField(key, String.valueOf(v), source);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void parseUserDataJson(String json, String source) {
        if (json == null) {
            return;
        }
        String s = json.trim();
        if (!s.startsWith("{")) {
            return;
        }
        try {
            JSONObject root = new JSONObject(s);
            JSONObject data = root.optJSONObject("data");
            JSONObject info = data != null ? data : root;
            String id = optStringAny(info, "id", "accountId");
            if (looksLikeAccountId(id)) {
                putString("account_id", id, source + ":userData");
            }
            String deviceId = optStringAny(info, "deviceId", "device_id");
            if (isMeaningful(deviceId)) {
                putString("uaa_device_id", deviceId, source + ":userData");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void handleUserField(String key, String value, String source) {
        if (!isMeaningful(value)) {
            return;
        }
        if (key.equals("id") || key.equals("accountid")) {
            if (looksLikeAccountId(value)) {
                putString("account_id", value, source);
            }
        } else if (key.equals("deviceid") || key.equals("device_id")) {
            putString("uaa_device_id", value, source);
        }
    }

    // ---------------------------------------------------------------------
    // Persistence
    // ---------------------------------------------------------------------

    private static void putString(String key, String value, String source) {
        if (value == null) {
            return;
        }
        String v = value.trim();
        if (!isMeaningful(v)) {
            return;
        }
        if (!isCaptureEnabled()) {
            return;
        }
        boolean changed = false;
        synchronized (LOCK) {
            try {
                if (!v.equals(CAPTURED.optString(key, ""))) {
                    CAPTURED.put(key, v);
                    changed = true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (changed) {
            log("captured " + key + " from " + source + " (len=" + v.length() + ")");
            persist(source);
        }
    }

    private static void putLong(String key, long value, String source) {
        if (value <= 0) {
            return;
        }
        if (!isCaptureEnabled()) {
            return;
        }
        boolean changed = false;
        synchronized (LOCK) {
            try {
                if (CAPTURED.optLong(key, 0L) != value) {
                    CAPTURED.put(key, value);
                    changed = true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (changed) {
            log("captured " + key + " from " + source + " = " + value);
            persist(source);
        }
    }

    private static void persist(String reason) {
        synchronized (LOCK) {
            try {
                Context ctx = findContext();
                if (ctx == null) {
                    return;
                }
                if (!baseLoaded) {
                    loadBaseLocked(ctx);
                }
                Iterator<String> it = CAPTURED.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    Object v = CAPTURED.opt(k);
                    if (v != null) {
                        BASE.put(k, v);
                    }
                }
                if (!statusPushed) {
                    pushStatusIfPossible();
                }
                if (!hasCapturedCredentialsLocked()) {
                    return;
                }
                ensureDefaultsLocked();
                String json = BASE.toString(2);

                pushSessionToProvider(ctx, json);

                File dir = ctx.getExternalFilesDir(null);
                if (dir == null) {
                    dir = ctx.getFilesDir();
                }
                if (dir != null) {
                    if (!dir.exists()) {
                        dir.mkdirs();
                    }
                    File out = new File(dir, FILE_NAME);
                    if (!json.equals(readText(out))) {
                        writeAtomic(out, json);
                        log("saved -> " + out.getAbsolutePath() + " (" + reason + ")");
                    }
                }

                // Optional convenience copy; silently ignored when scoped storage blocks it.
                try {
                    File dlDir = new File("/sdcard/Download");
                    if (dlDir.isDirectory()) {
                        File dl = new File(dlDir, FILE_NAME);
                        if (!json.equals(readText(dl))) {
                            writeAtomic(dl, json);
                            log("saved -> " + dl.getAbsolutePath());
                        }
                    }
                } catch (Throwable ignored) {
                }
            } catch (Throwable t) {
                log("persist failed: " + t);
            }
        }
    }

    private static void loadBaseLocked(Context ctx) {
        baseLoaded = true;
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) {
                dir = ctx.getFilesDir();
            }
            if (dir != null) {
                String txt = readText(new File(dir, FILE_NAME));
                if (txt != null && txt.trim().startsWith("{")) {
                    JSONObject disk = new JSONObject(txt);
                    Iterator<String> it = disk.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        BASE.put(k, disk.opt(k));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        ensureDefaultsLocked();
    }

    private static void ensureDefaultsLocked() {
        try {
            for (String k : STRING_KEYS) {
                if (!BASE.has(k)) {
                    BASE.put(k, "");
                }
            }
            for (String k : LONG_KEYS) {
                if (!BASE.has(k)) {
                    BASE.put(k, 0L);
                }
            }
            if (!BASE.has("extra")) {
                BASE.put("extra", new JSONObject());
            }
        } catch (Throwable ignored) {
        }
    }

    private static String readText(File f) {
        if (f == null || !f.isFile()) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void writeAtomic(File out, String content) {
        File tmp = new File(out.getAbsolutePath() + ".tmp");
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(tmp, false);
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            try {
                fos.getFD().sync();
            } catch (Throwable ignored) {
            }
            fos.close();
            fos = null;
            if (out.exists() && !out.delete()) {
                // fall through; rename may fail on some filesystems
            }
            if (!tmp.renameTo(out)) {
                FileOutputStream direct = new FileOutputStream(out, false);
                try {
                    direct.write(content.getBytes(StandardCharsets.UTF_8));
                    direct.flush();
                } finally {
                    direct.close();
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            log("write failed: " + t);
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
            if (tmp.exists()) {
                tmp.delete();
            }
        }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private static Class<?> loadClass(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void hookAll(Class<?> clazz, String methodName, XC_MethodHook hook) {
        if (clazz == null) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(clazz, methodName, hook);
        } catch (Throwable t) {
            log("hook " + clazz.getName() + "." + methodName + " failed: " + t);
        }
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) {
            return null;
        }
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String callStringNoArg(Object target, String name) {
        Object r = invokeNoArg(target, name);
        return r == null ? null : String.valueOf(r);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> headersToMap(Object headers) {
        if (headers == null) {
            return null;
        }
        try {
            Method m = headers.getClass().getMethod("toMultimap");
            m.setAccessible(true);
            Object r = m.invoke(headers);
            if (r instanceof Map) {
                return (Map<String, List<String>>) r;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (headers instanceof Iterable) {
                Map<String, List<String>> out = new LinkedHashMap<>();
                for (Object item : (Iterable<?>) headers) {
                    if (item == null) {
                        continue;
                    }
                    Object k = invokeNoArg(item, "first");
                    Object v = invokeNoArg(item, "second");
                    if (k == null) {
                        Field f = findField(item.getClass(), "first");
                        if (f != null) {
                            f.setAccessible(true);
                            k = f.get(item);
                        }
                    }
                    if (v == null) {
                        Field f = findField(item.getClass(), "second");
                        if (f != null) {
                            f.setAccessible(true);
                            v = f.get(item);
                        }
                    }
                    if (k != null && v != null) {
                        String ks = String.valueOf(k);
                        String vs = String.valueOf(v);
                        List<String> list = out.get(ks);
                        if (list == null) {
                            list = new java.util.ArrayList<>();
                            out.put(ks, list);
                        }
                        list.add(vs);
                    }
                }
                return out;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static final class UrlInfo {
        String scheme;
        String host = "";
        String path = "";
        String query;
    }

    private static UrlInfo parseUrl(String url) {
        UrlInfo u = new UrlInfo();
        try {
            String rest = url;
            int schemeIdx = rest.indexOf("://");
            if (schemeIdx > 0) {
                u.scheme = rest.substring(0, schemeIdx);
                rest = rest.substring(schemeIdx + 3);
            }
            int slash = rest.indexOf('/');
            int q = rest.indexOf('?');
            int hostEnd;
            if (slash >= 0 && (q < 0 || slash < q)) {
                hostEnd = slash;
            } else if (q >= 0) {
                hostEnd = q;
            } else {
                hostEnd = rest.length();
            }
            u.host = rest.substring(0, hostEnd).toLowerCase(Locale.ROOT);
            if (slash >= 0) {
                int pathEnd = q >= 0 && q > slash ? q : rest.length();
                u.path = rest.substring(slash, pathEnd);
            }
            if (q >= 0) {
                int hash = rest.indexOf('#', q);
                u.query = hash > q ? rest.substring(q + 1, hash) : rest.substring(q + 1);
            }
        } catch (Throwable ignored) {
        }
        return u;
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new LinkedHashMap<>();
        if (query == null) {
            return out;
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                out.put(java.net.URLDecoder.decode(k, "UTF-8"),
                        java.net.URLDecoder.decode(v, "UTF-8"));
            } catch (Throwable ignored) {
                out.put(k, v);
            }
        }
        return out;
    }

    private static boolean isUaaHost(String host) {
        if (host == null) {
            return false;
        }
        return host.contains("app-services.lynkco.com.cn")
                || host.contains("app-api-gw-toc.lynkco.com")
                || host.contains("h5-api.lynkco.com")
                || (host.contains("lynkco.com") && !isGricHost(host));
    }

    private static boolean isGricHost(String host) {
        if (host == null) {
            return false;
        }
        return host.contains("gric") && (host.contains("geely") || host.contains("geely-test"));
    }

    private static boolean looksLikeAuthUrl(UrlInfo u) {
        if (u == null) {
            return false;
        }
        String h = u.host;
        String p = u.path == null ? "" : u.path.toLowerCase(Locale.ROOT);
        if (!(h.contains("lynkco") || h.contains("geely"))) {
            return false;
        }
        return p.contains("/auth/") || p.contains("login") || p.contains("token")
                || p.contains("refresh") || p.contains("/oauth");
    }

    private static boolean isJwt(String s) {
        if (s == null || s.length() < 30) {
            return false;
        }
        int p1 = s.indexOf('.');
        if (p1 <= 0) {
            return false;
        }
        int p2 = s.indexOf('.', p1 + 1);
        if (p2 <= p1 + 1 || p2 >= s.length() - 5) {
            return false;
        }
        return s.indexOf('.', p2 + 1) < 0;
    }

    private static JSONObject nestedObject(Object node, String key, int depth) {
        if (node == null || depth > 5) {
            return null;
        }
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject direct = o.optJSONObject(key);
            if (direct != null) {
                return direct;
            }
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = o.opt(k);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    JSONObject r = nestedObject(v, key, depth + 1);
                    if (r != null) {
                        return r;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                Object v = a.opt(i);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    JSONObject r = nestedObject(v, key, depth + 1);
                    if (r != null) {
                        return r;
                    }
                }
            }
        }
        return null;
    }

    private static JSONObject objectContainingKey(Object node, String key, int depth) {
        if (node == null || depth > 5) {
            return null;
        }
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            if (o.has(key) && !o.isNull(key)) {
                return o;
            }
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = o.opt(k);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    JSONObject r = objectContainingKey(v, key, depth + 1);
                    if (r != null) {
                        return r;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                Object v = a.opt(i);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    JSONObject r = objectContainingKey(v, key, depth + 1);
                    if (r != null) {
                        return r;
                    }
                }
            }
        }
        return null;
    }

    private static String optStringAny(JSONObject o, String... keys) {
        if (o == null) {
            return "";
        }
        for (String k : keys) {
            try {
                if (o.has(k) && !o.isNull(k)) {
                    Object v = o.opt(k);
                    String s = String.valueOf(v).trim();
                    if (isMeaningful(s)) {
                        return s;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    private static long optLongAny(JSONObject o, String... keys) {
        if (o == null) {
            return 0L;
        }
        for (String k : keys) {
            try {
                if (o.has(k) && !o.isNull(k)) {
                    Object v = o.opt(k);
                    if (v instanceof Number) {
                        return ((Number) v).longValue();
                    }
                    if (v instanceof String) {
                        return Long.parseLong(((String) v).trim());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return 0L;
    }

    private static long normalizeEpochMillis(long value) {
        if (value <= 0) {
            return 0L;
        }
        return value < 100000000000L ? value * 1000L : value;
    }

    private static boolean looksLikeAccountId(String s) {
        if (s == null) {
            return false;
        }
        String v = s.trim();
        if (v.length() < 6) {
            return false;
        }
        for (int i = 0; i < v.length(); i++) {
            if (!Character.isDigit(v.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMeaningful(String s) {
        if (s == null) {
            return false;
        }
        String v = s.trim();
        return !v.isEmpty() && !"null".equalsIgnoreCase(v) && !"0".equals(v);
    }

    private static void log(String msg) {
        try {
            XposedBridge.log(TAG + ": " + msg);
        } catch (Throwable ignored) {
        }
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }
}
