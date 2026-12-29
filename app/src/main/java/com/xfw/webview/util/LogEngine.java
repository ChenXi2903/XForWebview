package com.xfw.webview.util;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Process;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * XFW 结构化流式日志引擎。
 *
 * <p>所有日志走同一条管线：
 * 1) 生成规范单行文本（见 {@link LogSpec}）；
 * 2) 写入当前进程环形缓冲，供设置页/诊断快速读取；
 * 3) 同步写 Android 原生 logcat（tag = XFW-模块，可用 {@code adb logcat -s XFW-CACHE} 实时流式查看）；
 * 4) 异步追加到私有滚动日志文件 files/xfw_logs/xfw.log（512KB × 3 滚动，逐行 flush）。
 *
 * <p>旧代码里的 {@code LogBus.add("...")} 保持兼容，会自动按调用类和消息内容推断模块、级别和事件名。
 */
public final class LogEngine {
    private static final Object LOCK = new Object();
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US)
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter HUMAN_FMT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault());

    private static final ArrayDeque<Entry> RING = new ArrayDeque<>();
    private static final AtomicLong SEQ = new AtomicLong(0);

    private static Context appCtx;
    private static boolean started = false;
    private static boolean crashHandlerInstalled = false;
    private static long sessionStartMs = System.currentTimeMillis();
    private static String sessionId = newSessionId();
    private static String versionName = "?";
    private static int versionCode = 0;
    private static String processName = "?";
    private static String abi = "?";
    private static String logDirPath = "(未初始化)";

    // Writer-thread-only state.
    private static File logDir;
    private static File currentFile;
    private static ExecutorService writer;
    private static BufferedWriter fileOut;
    private static long fileSize = 0L;

    private LogEngine() {}

    public static void init(Context context) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        final boolean firstInit;
        synchronized (LOCK) {
            if (started) return;
            appCtx = app;
            sessionStartMs = System.currentTimeMillis();
            sessionId = newSessionId();
            readPackageMeta(app);
            processName = resolveProcessName(app);
            try {
                String[] abis = Build.SUPPORTED_ABIS;
                if (abis != null && abis.length > 0) abi = abis[0];
            } catch (Throwable ignored) {}
            logDir = new File(app.getFilesDir(), "xfw_logs");
            //noinspection ResultOfMethodCallIgnored
            if (!logDir.exists()) logDir.mkdirs();
            currentFile = new File(logDir, "xfw.log");
            logDirPath = "files/xfw_logs/xfw.log";
            // Keep the tail of the previous run in memory so a crash can be diagnosed after restart.
            List<String> tail = readTailLines(currentFile, LogSpec.BOOT_TAIL_LINES);
            for (String line : tail) {
                if (line != null && !line.isEmpty()) RING.addLast(Entry.fromLine(line));
            }
            trimRingLocked();
            writer = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "xfw-log-stream");
                t.setDaemon(true);
                return t;
            });
            writer.submit(LogEngine::openFileOnWriter);
            started = true;
            firstInit = true;
        }
        if (firstInit) {
            installCrashHandler();
            log(LogSpec.Level.INFO, LogSpec.Module.APP, "SESSION_START",
                    "schema=" + LogSpec.SCHEMA
                            + " patch=" + LogSpec.PATCH_TAG
                            + " app=" + versionName + "(" + versionCode + ")"
                            + " process=" + processName
                            + " pid=" + Process.myPid()
                            + " abi=" + abi
                            + " stream=" + logDirPath);
        }
    }

    private static void readPackageMeta(Context app) {
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            versionName = pi.versionName == null ? "?" : pi.versionName;
            if (Build.VERSION.SDK_INT >= 28) versionCode = (int) pi.getLongVersionCode();
            else versionCode = pi.versionCode;
        } catch (Throwable ignored) {}
    }

    private static String resolveProcessName(Context app) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                String n = android.app.Application.getProcessName();
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Throwable ignored) {}
        try {
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> list = am.getRunningAppProcesses();
                if (list != null) {
                    int pid = Process.myPid();
                    for (ActivityManager.RunningAppProcessInfo p : list) {
                        if (p != null && p.pid == pid) return p.processName;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return app.getPackageName();
    }

    private static String newSessionId() {
        long t = System.currentTimeMillis();
        int r = (int) (Math.random() * 0x1000);
        String a = Long.toString(t & 0xFFFFF, 36);
        String b = Integer.toString(r, 36);
        return "S-" + a + b;
    }

    public static void log(LogSpec.Level level, LogSpec.Module module, String event, String detail) {
        if (level == null) level = LogSpec.Level.INFO;
        if (module == null) module = LogSpec.Module.SYS;
        final String cleanEvent = normalizeEvent(event);
        String d = detail == null ? "" : detail;
        if (d.length() > LogSpec.MAX_DETAIL_CHARS) {
            d = d.substring(0, LogSpec.MAX_DETAIL_CHARS) + "...(truncated)";
        }
        d = sanitizeDetail(d);
        final String threadName = sanitizeThread(Thread.currentThread().getName());
        final long now = System.currentTimeMillis();
        final String sess;
        synchronized (LOCK) { sess = sessionId; }
        final String line = formatLine(now, level, module, cleanEvent, d, threadName, sess);
        final Entry entry = new Entry(now, level, module, cleanEvent, d, threadName, sess, line);
        synchronized (LOCK) {
            RING.addLast(entry);
            trimRingLocked();
        }
        try {
            android.util.Log.println(level.logcatPriority, module.logcatTag(), line);
        } catch (Throwable ignored) {}
        final ExecutorService w;
        synchronized (LOCK) { w = writer; }
        if (w != null) {
            try {
                w.submit(() -> appendLineOnWriter(line));
            } catch (Throwable ignored) {}
        }
    }

    /** Compatibility entry point for existing call sites. */
    public static void legacy(String message) {
        if (message == null) return;
        final String caller = findCallerClass();
        final LogSpec.Module module = inferModule(caller, message);
        final LogSpec.Level level = inferLevel(message);
        final String event = inferEvent(module, message);
        log(level, module, event, message);
    }

    private static String findCallerClass() {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (StackTraceElement e : st) {
                if (e == null) continue;
                String c = e.getClassName();
                if (c == null) continue;
                if (c.equals(LogBus.class.getName()) || c.equals(LogEngine.class.getName())) continue;
                if (c.startsWith("java.") || c.startsWith("android.") || c.startsWith("jdk.")) continue;
                int dot = c.lastIndexOf('.');
                return dot >= 0 ? c.substring(dot + 1) : c;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static LogSpec.Module inferModule(String caller, String message) {
        final String c = caller == null ? "" : caller;
        final String l = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (c.contains("MainActivity")) {
            if (containsAny(l, "overlay", "popup", "webview", "web tab", "tab guard", "login",
                    "external scheme", "blocked scheme", "ssl", "renderer", "console[", "full webview mode")) {
                return LogSpec.Module.WEBVIEW;
            }
            if (l.contains("search ")) return LogSpec.Module.FEED;
            if (l.contains("engine hook")) return LogSpec.Module.ENGINE;
            return LogSpec.Module.HOME;
        }
        if (c.contains("SettingsActivity")) return LogSpec.Module.SETTINGS;
        if (c.contains("OfflineCacheActivity")) {
            if (containsAny(l, "offline scroll", "offline manual start")) return LogSpec.Module.CACHE_UI;
            return LogSpec.Module.CACHE_UI;
        }
        if (c.contains("OfflineCacheManager") || c.contains("OfflineAutoCache")
                || c.contains("OfflineEngineHost") || c.contains("OfflineCacheService")) {
            return LogSpec.Module.CACHE;
        }
        if (c.contains("OfflineNetworkMonitor")) return LogSpec.Module.NET;
        if (c.contains("MediaViewerActivity") || c.contains("OfflineVideoStore")) return LogSpec.Module.MEDIA;
        if (c.contains("ImageLoader")) return LogSpec.Module.IMAGE;
        if (c.contains("TranslationService")) return LogSpec.Module.TRANS;
        if (c.contains("EngineController")) {
            if (l.startsWith("probe") || l.contains("probe:")) return LogSpec.Module.NET;
            return LogSpec.Module.ENGINE;
        }
        if (c.contains("TweetAdapter")) {
            if (l.contains("image")) return LogSpec.Module.IMAGE;
            if (containsAny(l, "video", "gif", "media")) return LogSpec.Module.MEDIA;
            if (l.contains("translat")) return LogSpec.Module.TRANS;
            return LogSpec.Module.IMAGE;
        }
        if (c.contains("TweetDetailActivity")) return LogSpec.Module.DETAIL;
        if (c.contains("ProfileActivity")) return LogSpec.Module.PROFILE;
        if (c.contains("WebBrowserActivity")) return LogSpec.Module.WEBVIEW;
        if (c.contains("WebPermissionHelper")) return LogSpec.Module.PERM;
        if (c.contains("FeedStore") || c.contains("OfflineStore") || c.contains("Prefs")) return LogSpec.Module.STORE;
        if (c.contains("OfflineActionQueue")) return LogSpec.Module.ACTION;
        if (c.contains("Update")) return LogSpec.Module.UPDATE;
        if (c.contains("App")) return LogSpec.Module.APP;
        return LogSpec.Module.SYS;
    }

    private static LogSpec.Level inferLevel(String message) {
        final String l = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (containsAny(l, "failed", "failure", " error", "error:", "exception", "crash", "timeout",
                "renderer gone", "blocked", "rejected", "ssl error", "load error", "corrupt",
                "no complete posts", "fallback skipped", "fallback prepare error", "set uri error",
                "speed error", "payload error", "uncaught")) {
            return LogSpec.Level.ERROR;
        }
        if (containsAny(l, "ignored", "stale", "skip", "skipped", "fallback", "expired", "unreachable",
                "no bottom cursor", "empty page", "paused", "pause", "no complete", "mark=0", "not reachable")) {
            return LogSpec.Level.WARN;
        }
        return LogSpec.Level.INFO;
    }

    private static String inferEvent(LogSpec.Module module, String message) {
        final String m = message == null ? "" : message.trim();
        final String l = m.toLowerCase(Locale.ROOT);
        if (l.startsWith("offline cache:")) {
            String rest = l.substring("offline cache:".length()).trim();
            if (rest.startsWith("start build")) return "CACHE_START";
            if (rest.startsWith("failed")) return "CACHE_FAIL";
            if (rest.startsWith("selected=")) return "CACHE_SELECTED";
            if (rest.startsWith("home exclusion keys")) return "CACHE_HOME_EXCLUDE";
            if (rest.startsWith("detail timeout")) return "CACHE_DETAIL_TIMEOUT";
            if (rest.startsWith("post detail failed")) return "CACHE_DETAIL_FAILED";
            if (rest.startsWith("post images done")) return "CACHE_IMAGES_DONE";
            if (rest.startsWith("post videos done")) return "CACHE_VIDEOS_DONE";
            if (rest.startsWith("post complete")) return "CACHE_POST_DONE";
            if (rest.startsWith("saved")) return "CACHE_SAVED";
            if (rest.startsWith("pause") || rest.startsWith("paused") || rest.startsWith("resumed")) return "CACHE_PAUSE";
            if (rest.startsWith("manual delete")) return "CACHE_DELETE";
            if (rest.startsWith("expired")) return "CACHE_EXPIRE";
            if (rest.startsWith("post ")) return "CACHE_POST";
            return "CACHE_EVENT";
        }
        if (l.startsWith("offline scroll save")) return "SCROLL_SAVE";
        if (l.startsWith("offline scroll restore")) return "SCROLL_RESTORE";
        if (l.startsWith("offline net mark")) return "NET_MARK";
        if (l.startsWith("offline engine ready")) return "CACHE_ENGINE_READY";
        if (l.startsWith("offline engine payload error")) return "CACHE_ENGINE_PAYLOAD_ERROR";
        if (l.startsWith("offline engine: starting")) return "CACHE_ENGINE_START";
        if (l.startsWith("offline engine: released")) return "CACHE_ENGINE_RELEASE";
        if (l.startsWith("offline engine:")) return "CACHE_ENGINE_EVENT";
        if (l.startsWith("overlay load error")) return "OVERLAY_LOAD_ERROR";
        if (l.startsWith("overlay page start")) return "OVERLAY_PAGE_START";
        if (l.startsWith("overlay page finished")) return "OVERLAY_PAGE_FINISHED";
        if (l.startsWith("overlay ssl error")) return "OVERLAY_SSL_ERROR";
        if (l.startsWith("overlay renderer")) return "OVERLAY_RENDERER";
        if (l.startsWith("overlay blank")) return "OVERLAY_BLANK";
        if (l.startsWith("video error")) return "VIDEO_ERROR";
        if (l.startsWith("video buffering")) return "VIDEO_BUFFERING";
        if (l.startsWith("video ready")) return "VIDEO_READY";
        if (l.startsWith("video auto quality")) return "VIDEO_AUTO_QUALITY";
        if (l.startsWith("video load")) return "VIDEO_LOAD";
        if (l.startsWith("home refresh request")) return "HOME_REFRESH_REQUEST";
        if (l.startsWith("home refresh timeout")) return "HOME_REFRESH_TIMEOUT";
        if (l.startsWith("home refresh action failed")) return "HOME_REFRESH_FAILED";
        if (l.startsWith("home loadmore request")) return "HOME_LOADMORE_REQUEST";
        if (l.startsWith("home loadmore timeout")) return "HOME_LOADMORE_TIMEOUT";
        if (l.startsWith("home loadmore action failed")) return "HOME_LOADMORE_FAILED";
        if (l.startsWith("home payload ignored")) return "HOME_PAYLOAD_IGNORED";
        if (l.startsWith("home accepted")) return "HOME_PAYLOAD_ACCEPTED";
        if (l.startsWith("probe:")) return "NET_PROBE";
        // Generic: derive a stable event code from the English prefix before ':'/'='/noise.
        String cut = m;
        int colon = cut.indexOf(':');
        if (colon > 0) cut = cut.substring(0, colon);
        int eq = cut.indexOf('=');
        if (eq > 0) cut = cut.substring(0, eq);
        int at = cut.indexOf(" @ ");
        if (at > 0) cut = cut.substring(0, at);
        int paren = cut.indexOf(" (");
        if (paren > 0) cut = cut.substring(0, paren);
        String ev = normalizeEvent(cut);
        if (ev.length() > 40) ev = ev.substring(0, 40);
        return ev;
    }

    private static String formatLine(long ts, LogSpec.Level level, LogSpec.Module module,
                                     String event, String detail, String thread, String sess) {
        return TS_FMT.format(Instant.ofEpochMilli(ts)) + " " + level.code + " " + module.code
                + " [" + thread + "/" + sess + "] " + event + ": " + detail;
    }

    private static String sanitizeDetail(String detail) {
        if (detail == null) return "";
        String s = detail.replace("\r\n", "\\n").replace('\n', ' ').replace('\r', ' ').trim();
        return s;
    }

    private static String sanitizeThread(String name) {
        if (name == null || name.trim().isEmpty()) return "unknown";
        String s = name.trim().replaceAll("\\s+", "_");
        if (s.length() > 40) s = s.substring(0, 40);
        return s;
    }

    private static String normalizeEvent(String event) {
        if (event == null) return "EVENT";
        String s = event.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
        while (s.startsWith("_")) s = s.substring(1);
        while (s.endsWith("_")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) return "EVENT";
        if (s.length() > 48) s = s.substring(0, 48);
        return s;
    }

    private static boolean containsAny(String text, String... needles) {
        for (String n : needles) if (n != null && text.contains(n)) return true;
        return false;
    }

    private static void trimRingLocked() {
        while (RING.size() > LogSpec.RING_MAX) RING.removeFirst();
    }

    // ---------------- Streaming file writer (single writer thread) ----------------

    private static void openFileOnWriter() {
        try {
            if (currentFile == null) return;
            File parent = currentFile.getParentFile();
            if (parent != null && !parent.exists()) //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            fileSize = currentFile.exists() ? currentFile.length() : 0L;
            fileOut = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(currentFile, true), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            fileOut = null;
        }
    }

    private static void closeFileOnWriter() {
        if (fileOut != null) {
            try { fileOut.flush(); } catch (Throwable ignored) {}
            try { fileOut.close(); } catch (Throwable ignored) {}
            fileOut = null;
        }
    }

    private static void appendLineOnWriter(String line) {
        if (currentFile == null) return;
        try {
            if (fileOut == null) openFileOnWriter();
            if (fileOut == null) return;
            int bytes = line.getBytes(StandardCharsets.UTF_8).length + 1;
            if (fileSize > 0 && fileSize + bytes > LogSpec.STREAM_MAX_BYTES) {
                closeFileOnWriter();
                rotateFilesOnWriter();
                openFileOnWriter();
                if (fileOut == null) return;
            }
            fileOut.write(line);
            fileOut.newLine();
            fileOut.flush();
            fileSize += bytes;
        } catch (Throwable t) {
            closeFileOnWriter();
        }
    }

    private static void rotateFilesOnWriter() {
        if (logDir == null) return;
        try {
            int last = Math.max(1, LogSpec.STREAM_ROTATE_FILES - 1);
            File oldest = new File(logDir, "xfw.log." + last);
            //noinspection ResultOfMethodCallIgnored
            if (oldest.exists()) oldest.delete();
            for (int i = last - 1; i >= 1; i--) {
                File src = new File(logDir, "xfw.log." + i);
                File dst = new File(logDir, "xfw.log." + (i + 1));
                if (src.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    if (dst.exists()) dst.delete();
                    //noinspection ResultOfMethodCallIgnored
                    src.renameTo(dst);
                }
            }
            File cur = new File(logDir, "xfw.log");
            if (cur.exists()) {
                File dst = new File(logDir, "xfw.log.1");
                //noinspection ResultOfMethodCallIgnored
                if (dst.exists()) dst.delete();
                //noinspection ResultOfMethodCallIgnored
                cur.renameTo(dst);
            }
        } catch (Throwable ignored) {}
        fileSize = 0L;
    }

    public static void flush() {
        flush(900L);
    }

    private static void flush(long timeoutMs) {
        final ExecutorService w;
        synchronized (LOCK) { w = writer; }
        if (w == null) return;
        try {
            Future<?> f = w.submit(() -> {});
            f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {}
    }

    public static void clear() {
        final String header = formatLine(System.currentTimeMillis(), LogSpec.Level.INFO, LogSpec.Module.APP,
                "SESSION_START", "schema=" + LogSpec.SCHEMA + " patch=" + LogSpec.PATCH_TAG
                        + " app=" + versionName + "(" + versionCode + ") reason=logs_cleared",
                "main", currentSessionId());
        synchronized (LOCK) { RING.clear(); }
        final ExecutorService w;
        synchronized (LOCK) { w = writer; }
        if (w != null) {
            try {
                w.submit(() -> {
                    closeFileOnWriter();
                    if (logDir != null) {
                        for (int i = Math.max(1, LogSpec.STREAM_ROTATE_FILES - 1); i >= 1; i--) {
                            //noinspection ResultOfMethodCallIgnored
                            new File(logDir, "xfw.log." + i).delete();
                        }
                        if (currentFile != null) //noinspection ResultOfMethodCallIgnored
                            currentFile.delete();
                    }
                    fileSize = 0L;
                    openFileOnWriter();
                    if (fileOut != null) {
                        try {
                            fileOut.write(header);
                            fileOut.newLine();
                            fileOut.flush();
                            fileSize = header.getBytes(StandardCharsets.UTF_8).length + 1;
                        } catch (Throwable ignored) {}
                    }
                });
            } catch (Throwable ignored) {}
        }
        log(LogSpec.Level.INFO, LogSpec.Module.APP, "LOG_CLEARED", "scope=file+memory");
    }

    private static String currentSessionId() {
        synchronized (LOCK) { return sessionId; }
    }

    // ---------------- Crash capture ----------------

    private static void installCrashHandler() {
        synchronized (LOCK) {
            if (crashHandlerInstalled) return;
            crashHandlerInstalled = true;
        }
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                String stack = android.util.Log.getStackTraceString(e);
                log(LogSpec.Level.FATAL, LogSpec.Module.APP, "UNCAUGHT_EXCEPTION",
                        "thread=" + (t == null ? "?" : t.getName())
                                + " type=" + (e == null ? "?" : e.getClass().getName())
                                + " stack=" + stack);
                flush(1500L);
            } catch (Throwable ignored) {}
            if (prev != null) {
                try { prev.uncaughtException(t, e); } catch (Throwable ignored) {}
            }
        });
    }

    // ---------------- Reading / report / diagnosis ----------------

    public static List<String> snapshot() {
        synchronized (LOCK) {
            List<String> out = new ArrayList<>(RING.size());
            for (Entry e : RING) out.add(e.render());
            return out;
        }
    }

    /** 内存日志对应的快速定位摘要（供设置页日志弹窗顶部展示）。 */
    public static String diagnosisSummary() {
        final List<Entry> entries;
        synchronized (LOCK) { entries = new ArrayList<>(RING); }
        return buildDiagnosis(entries);
    }

    public static String buildReport(Context context, String configLines) {
        flush(900L);
        final List<Entry> entries;
        synchronized (LOCK) { entries = new ArrayList<>(RING); }
        final List<String> streamLines = readRecentStreamLines(LogSpec.REPORT_TAIL_LINES);
        final Context ctx = context != null ? context : appCtx;
        String vName = versionName;
        int vCode = versionCode;
        if (ctx != null && "?".equals(vName)) {
            try {
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                vName = pi.versionName == null ? "?" : pi.versionName;
                vCode = Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
            } catch (Throwable ignored) {}
        }
        final String sess = currentSessionId();
        StringBuilder sb = new StringBuilder();
        sb.append("XFW 诊断日志 (").append(LogSpec.SCHEMA).append(")\n");
        sb.append("导出时间: ").append(HUMAN_FMT.format(Instant.ofEpochMilli(System.currentTimeMillis()))).append("\n");
        sb.append("应用版本: ").append(vName).append(" (versionCode=").append(vCode).append(")\n");
        sb.append("补丁: ").append(LogSpec.PATCH_TAG).append("\n");
        sb.append("日志规范: ").append(LogSpec.SCHEMA).append("\n");
        sb.append("会话: ").append(sess).append(" | 启动: ")
                .append(HUMAN_FMT.format(Instant.ofEpochMilli(sessionStartMs))).append("\n");
        sb.append("进程: ").append(processName).append(" (pid=").append(Process.myPid()).append(")")
                .append(" | ABI: ").append(abi).append("\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("系统: Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("日志流文件: ").append(logDirPath).append("（上限 ")
                .append(LogSpec.STREAM_MAX_BYTES / 1024).append("KB × ").append(LogSpec.STREAM_ROTATE_FILES)
                .append(" 滚动，逐行写入）\n");
        if (configLines != null && !configLines.trim().isEmpty()) {
            sb.append("---- 配置快照 ----\n").append(configLines.trim()).append("\n");
        }
        sb.append("---- 快速定位 ----\n");
        sb.append(buildDiagnosis(entries));
        sb.append("---- 模块标注说明 ----\n");
        for (LogSpec.Module m : LogSpec.Module.values()) {
            sb.append("  ").append(m.code).append(" = ").append(m.description).append('\n');
        }
        sb.append("---- 日志流（最近 ").append(streamLines.size()).append(" 行）----\n");
        if (streamLines.isEmpty()) {
            for (Entry e : entries) sb.append(e.render()).append('\n');
        } else {
            for (String l : streamLines) sb.append(l).append('\n');
        }
        return sb.toString();
    }

    private static String buildDiagnosis(List<Entry> entries) {
        int d = 0, i = 0, w = 0, eCount = 0, f = 0;
        Map<LogSpec.Module, int[]> stats = new EnumMap<>(LogSpec.Module.class);
        for (Entry en : entries) {
            switch (en.level) {
                case DEBUG: d++; break;
                case INFO: i++; break;
                case WARN: w++; break;
                case ERROR: eCount++; break;
                case FATAL: f++; break;
            }
            int[] arr = stats.get(en.module);
            if (arr == null) { arr = new int[3]; stats.put(en.module, arr); }
            arr[0]++;
            if (en.level == LogSpec.Level.WARN) arr[1]++;
            if (en.level.rank >= LogSpec.Level.ERROR.rank) arr[2]++;
        }
        // Sort modules by total count descending for quick filtering.
        List<Map.Entry<LogSpec.Module, int[]>> mods = new ArrayList<>(stats.entrySet());
        mods.sort((a, b) -> Integer.compare(b.getValue()[0], a.getValue()[0]));
        StringBuilder sb = new StringBuilder();
        sb.append("级别统计: E=").append(eCount).append(" W=").append(w)
                .append(" I=").append(i).append(" D=").append(d).append(" F=").append(f).append('\n');
        sb.append("模块统计: ");
        if (mods.isEmpty()) sb.append("(无)");
        else {
            for (int idx = 0; idx < mods.size(); idx++) {
                if (idx > 0) sb.append(" | ");
                Map.Entry<LogSpec.Module, int[]> m = mods.get(idx);
                int[] v = m.getValue();
                sb.append(m.getKey().code).append('=').append(v[0])
                        .append("(W").append(v[1]).append("/E").append(v[2]).append(")");
            }
        }
        sb.append('\n');

        List<Entry> recentProblems = new ArrayList<>();
        for (int idx = entries.size() - 1; idx >= 0 && recentProblems.size() < 8; idx--) {
            Entry en = entries.get(idx);
            if (en.level.rank >= LogSpec.Level.WARN.rank) recentProblems.add(en);
        }
        sb.append("最近问题（W/E/F，最多 8 条，新的在前）:\n");
        if (recentProblems.isEmpty()) {
            sb.append("  (无)\n");
        } else {
            for (Entry en : recentProblems) {
                String detail = en.detail == null ? "" : en.detail;
                if (detail.length() > 150) detail = detail.substring(0, 150) + "…";
                sb.append("  [").append(shortTime(en)).append("] ")
                        .append(en.level.code).append('/').append(en.module.code).append(' ')
                        .append(en.event).append(" | ").append(detail).append('\n');
            }
        }

        boolean appCrash = false, netProblem = false, cacheProblem = false, imageProblem = false;
        boolean mediaProblem = false, engineProblem = false, webProblem = false, updateProblem = false;
        boolean actionProblem = false, transProblem = false, storeProblem = false, detailProblem = false;
        for (Entry en : entries) {
            String text = ((en.event == null ? "" : en.event) + " " + (en.detail == null ? "" : en.detail))
                    .toLowerCase(Locale.ROOT);
            boolean bad = en.level.rank >= LogSpec.Level.ERROR.rank;
            boolean warnOrBad = en.level.rank >= LogSpec.Level.WARN.rank;
            switch (en.module) {
                case APP:
                    if (bad && text.contains("uncaught_exception")) appCrash = true;
                    break;
                case NET:
                    if (bad || text.contains("mark=0") || text.contains("unreachable")) netProblem = true;
                    break;
                case CACHE:
                case CACHE_UI:
                    if (bad || text.contains("detail timeout") || text.contains("no complete posts")) cacheProblem = true;
                    break;
                case IMAGE:
                    if (bad || text.contains("invalid") || text.contains("corrupt")) imageProblem = true;
                    break;
                case MEDIA:
                    if (bad || text.contains("fallback skipped") || text.contains("fallback online")) mediaProblem = true;
                    break;
                case ENGINE:
                case HOME:
                case FEED:
                    if (bad || text.contains("payload ignored") || text.contains("stale")) engineProblem = true;
                    break;
                case WEBVIEW:
                    if (bad || text.contains("blank page") || text.contains("renderer gone")) webProblem = true;
                    break;
                case UPDATE:
                    if (bad) updateProblem = true;
                    break;
                case ACTION:
                    if (bad) actionProblem = true;
                    break;
                case TRANS:
                    if (bad) transProblem = true;
                    break;
                case STORE:
                    if (bad) storeProblem = true;
                    break;
                case DETAIL:
                    if (bad) detailProblem = true;
                    break;
                default:
                    break;
            }
        }
        LinkedHashSet<String> hints = new LinkedHashSet<>();
        if (appCrash) hints.add("APP：检测到 FATAL/UNCAUGHT_EXCEPTION，先看该行记录的异常类型和堆栈。");
        if (netProblem) hints.add("NET：出现网络不可达或探测失败（offline net mark=0/探测异常），优先检查梯子/Clash 与 X 连通性。");
        if (cacheProblem) hints.add("CACHE：离线缓存最近有失败/详情超时（CACHE_FAIL/CACHE_DETAIL_TIMEOUT），重点看对应帖子的详情与媒体下载记录；已完成帖子不受影响。");
        if (imageProblem) hints.add("IMAGE：图片加载/离线校验异常，查看 IMAGE 模块的失效删除与重下记录。");
        if (mediaProblem) hints.add("MEDIA：视频/GIF 播放、清晰度或在线兜底异常，查看 MEDIA 模块的 VIDEO_ERROR/fallback 记录。");
        if (engineProblem) hints.add("ENGINE/HOME/FEED：GraphQL 请求、刷新或载荷解析出现失败/超时/过期载荷，查看对应模块与登录态。");
        if (webProblem) hints.add("WEBVIEW：网页加载/白屏/渲染进程/SSL 出现错误，查看 WEBVIEW 模块最后几条事件。");
        if (updateProblem) hints.add("UPDATE：更新下载或安装出现错误，查看 UPDATE 模块。");
        if (actionProblem) hints.add("ACTION：离线互动同步出现错误，结合 NET 模块检查连通性与登录态。");
        if (transProblem) hints.add("TRANS：翻译失败或超时，查看 TRANS 模块重试记录。");
        if (storeProblem) hints.add("STORE：本地缓存读写/数据兼容出现错误，查看 STORE 模块。");
        if (detailProblem) hints.add("DETAIL：帖子详情加载/离线兜底异常，结合 CACHE 模块查看。");
        if (hints.isEmpty()) {
            hints.add("未发现 E/F 级错误；如果界面异常，可按功能模块筛选 W/I 日志（主流程 HOME/ENGINE/FEED，离线 CACHE/CACHE-UI，媒体 MEDIA/IMAGE，网络 NET）。");
        }
        sb.append("初步判断:\n");
        for (String h : hints) sb.append("  - ").append(h).append('\n');
        return sb.toString();
    }

    private static String shortTime(Entry en) {
        if (en.ts > 0) {
            return TS_FMT.format(Instant.ofEpochMilli(en.ts)).substring(11, 23);
        }
        String line = en.render();
        if (line != null && line.length() >= 23) return line.substring(11, 23);
        return "--:--:--.---";
    }

    private static List<String> readRecentStreamLines(int maxLines) {
        if (logDir == null) return new ArrayList<>();
        List<String> merged = new ArrayList<>();
        int rotated = Math.max(1, LogSpec.STREAM_ROTATE_FILES - 1);
        for (int i = rotated; i >= 1; i--) {
            File f = new File(logDir, "xfw.log." + i);
            merged.addAll(readTailLines(f, maxLines));
        }
        File cur = currentFile != null ? currentFile : new File(logDir, "xfw.log");
        merged.addAll(readTailLines(cur, maxLines));
        if (merged.size() > maxLines) {
            return new ArrayList<>(merged.subList(merged.size() - maxLines, merged.size()));
        }
        return merged;
    }

    private static List<String> readTailLines(File f, int maxLines) {
        List<String> out = new ArrayList<>();
        if (f == null || !f.exists() || f.length() <= 0 || maxLines <= 0) return out;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            long maxBytes = 256L * 1024L;
            long start = Math.max(0L, len - maxBytes);
            raf.seek(start);
            int size = (int) (len - start);
            byte[] buf = new byte[size];
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            if (start > 0) {
                int nl = text.indexOf('\n');
                if (nl >= 0) text = text.substring(nl + 1);
                else return out;
            }
            String[] arr = text.split("\n", -1);
            int last = arr.length;
            if (last > 0 && arr[last - 1].isEmpty()) last--;
            int from = Math.max(0, last - maxLines);
            for (int i = from; i < last; i++) {
                if (!arr[i].isEmpty()) out.add(arr[i]);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static final class Entry {
        final long ts;
        final LogSpec.Level level;
        final LogSpec.Module module;
        final String event;
        final String detail;
        final String thread;
        final String session;
        final String rawLine;

        Entry(long ts, LogSpec.Level level, LogSpec.Module module, String event, String detail,
              String thread, String session, String rawLine) {
            this.ts = ts;
            this.level = level;
            this.module = module;
            this.event = event;
            this.detail = detail;
            this.thread = thread;
            this.session = session;
            this.rawLine = rawLine;
        }

        String render() {
            return rawLine;
        }

        static Entry fromLine(String line) {
            if (line == null) {
                return new Entry(0, LogSpec.Level.INFO, LogSpec.Module.SYS, "RAW_LOG", "", "-", "-", "");
            }
            try {
                int p1 = line.indexOf(' ');
                int p2 = p1 < 0 ? -1 : line.indexOf(' ', p1 + 1);
                int p3 = p2 < 0 ? -1 : line.indexOf(' ', p2 + 1);
                int p4 = p3 < 0 ? -1 : line.indexOf(' ', p3 + 1);
                if (p1 > 0 && p2 > p1 && p3 > p2 && p4 > p3) {
                    String lv = line.substring(p1 + 1, p2);
                    String mod = line.substring(p2 + 1, p3);
                    String bracket = line.substring(p3 + 1, p4);
                    if (lv.length() == 1 && bracket.startsWith("[") && bracket.endsWith("]")) {
                        String rest = line.substring(p4 + 1);
                        int c = rest.indexOf(": ");
                        String ev = c > 0 ? rest.substring(0, c) : rest;
                        String detail = c > 0 ? rest.substring(c + 2) : "";
                        String inside = bracket.substring(1, bracket.length() - 1);
                        int slash = inside.indexOf("/S:");
                        String th = slash >= 0 ? inside.substring(0, slash) : inside;
                        String sess = slash >= 0 ? inside.substring(slash + 1) : "-";
                        return new Entry(0, LogSpec.Level.fromCode(lv), LogSpec.Module.fromCode(mod),
                                ev, detail, th, sess, line);
                    }
                }
            } catch (Throwable ignored) {}
            return new Entry(0, LogSpec.Level.INFO, LogSpec.Module.SYS, "RAW_LOG", "", "-", "-", line);
        }
    }
}
