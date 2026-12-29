package com.xfw.webview.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Translator for posts: translates foreign-language tweets into Simplified Chinese and caches results.
 *
 * Reliability notes:
 *  - Manual requests use a dedicated single-thread executor; auto translation uses a separate pool,
 *    so a backlog of auto requests can never block a user-triggered translation.
 *  - Every HTTP request has connect/read timeouts plus a hard overall deadline enforced by disconnecting
 *    the connection from a watchdog.
 *  - GET with short chunks is used because it is the most compatible form of the gtx endpoint.
 */
public class TranslationService {

    public interface Callback {
        void onResult(boolean ok, String translated, String srcLang, String error);
    }

    private static final String[] GOOGLE_ENDPOINTS = {
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&dj=1",
            "https://translate.google.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&dj=1"
    };
    private static final String DEEPL_ENDPOINT = "https://oneshot-free.www.deepl.com/v1/translate";
    private static final String DEEPLX_ENDPOINT = "https://deeplx.1stg.me/translate";
    private static final String[] PROVIDER_NAMES = {"google1", "google2", "deepl", "deeplx"};
    // Google 被出口 IP 限流时立刻换 DeepL / 镜像，不要再把 6 次尝试全砸在同一个 429 上。
    private static final int[] ATTEMPT_ORDER = {0, 2, 3, 1, 2, 3};
    private static final String DEEPL_UA = "DeepL/26.52 CFNetwork/3826.600.41 Darwin/25.0.0";
    private static final String DEEPL_INSTANCE_ID = UUID.randomUUID().toString();
    private static final String DEEPL_SESSION_ID = UUID.randomUUID().toString();
    private static final String TRANSLATE_UA = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";
    private static final int MAX_CHUNK = 400;
    private static final int MAX_CACHE = 600;
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 7500;
    /** 每次尝试的硬上限由高级参数决定，默认 8 秒（watchdog 主动断开）。 */
    private static final long DEFAULT_ATTEMPT_TIMEOUT_MS = 8000;
    private static final int DEFAULT_MAX_RETRIES = 5;
    private static final long AUTO_FAIL_BACKOFF_MS = 90_000;
    private static final long MIN_REQUEST_GAP_MS = 450L;

    private static TranslationService instance;
    private final Context ctx;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService manualPool = Executors.newSingleThreadExecutor();
    // 自动翻译串行执行，避免并发突发把 Google 翻译打到 429。
    private final ExecutorService autoPool = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
    private final Object rateLock = new Object();
    private long nextRequestAt = 0L;
    private final Map<String, Long> providerCooldownUntil = new HashMap<>();
    private long autoPauseUntil = 0L;
    private static final class Entry {
        final List<Callback> callbacks = new ArrayList<>();
        boolean manualRunning;
        boolean autoRunning;
        boolean finished;
    }

    private final Map<String, Entry> inFlight = new LinkedHashMap<>();
    private final Map<String, Long> failBackoff = new LinkedHashMap<>();
    private final LinkedHashMap<String, String[]> cache = new LinkedHashMap<String, String[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String[]> eldest) {
            return size() > MAX_CACHE;
        }
    };
    private final File cacheFile;

    private TranslationService(Context c) {
        ctx = c.getApplicationContext();
        prefs = new Prefs(ctx);
        cacheFile = new File(ctx.getFilesDir(), "translation_cache.json");
        loadCache();
    }

    public static synchronized TranslationService get(Context c) {
        if (instance == null) instance = new TranslationService(c);
        return instance;
    }

    public static boolean hasCjk(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch >= 0x4E00 && ch <= 0x9FFF) || (ch >= 0x3400 && ch <= 0x4DBF)
                    || (ch >= 0xF900 && ch <= 0xFAFF)) return true;
        }
        return false;
    }

    public static boolean isForeign(Tweet t) {
        if (t == null || t.text == null || t.text.trim().length() < 2) return false;
        String l = t.lang == null ? "" : t.lang.toLowerCase();
        if (l.startsWith("zh")) return false;
        if (l.isEmpty() || l.equals("und")) {
            // Missing/undefined lang on some tweets: fall back to script detection.
            String text = t.text;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if ((ch >= 0x4E00 && ch <= 0x9FFF) || (ch >= 0x3400 && ch <= 0x4DBF)
                        || (ch >= 0x3040 && ch <= 0x30FF) || (ch >= 0xAC00 && ch <= 0xD7AF)) return false;
            }
            return true;
        }
        return !(l.equals("qme") || l.equals("qht") || l.equals("zxx") || l.equals("art"));
    }

    public static String langLabel(String code) {
        if (code == null) return "";
        switch (code.toLowerCase()) {
            case "zh": case "zh-cn": case "zh-tw": return "中文";
            case "ja": return "日语";
            case "en": return "英语";
            case "ko": return "韩语";
            case "es": return "西班牙语";
            case "fr": return "法语";
            case "de": return "德语";
            case "ru": return "俄语";
            case "pt": return "葡萄牙语";
            case "it": return "意大利语";
            case "ar": return "阿拉伯语";
            case "th": return "泰语";
            case "vi": return "越南语";
            case "id": return "印尼语";
            case "tr": return "土耳其语";
            case "nl": return "荷兰语";
            case "pl": return "波兰语";
            case "hi": return "印地语";
            default: return code;
        }
    }

    public synchronized boolean isAutoPausedGlobally() {
        return autoPauseUntil > System.currentTimeMillis();
    }

    public synchronized boolean isAutoBackoff(String id) {
        if (id == null) return false;
        Long until = failBackoff.get(id);
        if (until == null) return false;
        if (until <= System.currentTimeMillis()) {
            failBackoff.remove(id);
            return false;
        }
        return true;
    }

    public void attachCached(Tweet t) {
        if (t == null || t.id == null || t.id.isEmpty()) return;
        if (t.translation != null && !t.translation.isEmpty()) return;
        String[] v = getCached(t.id);
        if (v != null) {
            t.translation = v[0];
            t.translationLang = v[1] == null ? "" : v[1];
            t.showTranslation = true;
            t.translationError = "";
        }
    }

    /**
     * Translates a tweet (or returns the cached translation).
     * @param userInitiated true for manual taps (dedicated fast lane + bypasses failure backoff)
     * Callback is always delivered on the main thread.
     */
    public void request(final Tweet t, final boolean userInitiated, final Callback cb) {
        if (t == null || t.text == null || t.text.trim().isEmpty()) {
            if (cb != null) cb.onResult(false, null, null, "内容为空");
            return;
        }
        String[] cached = getCached(t.id);
        if (cached != null) {
            t.translation = cached[0];
            t.translationLang = cached[1] == null ? "" : cached[1];
            t.translating = false;
            t.translationError = "";
            final String cText = cached[0], cLang = t.translationLang;
            if (cb != null) main.post(() -> cb.onResult(true, cText, cLang, null));
            return;
        }
        if (!userInitiated && (isAutoBackoff(t.id) || isAutoPausedGlobally())) {
            t.translating = false;
            if (cb != null) main.post(() -> cb.onResult(false, null, null, "自动翻译暂时不可用"));
            return;
        }
        final String id = t.id;
        boolean launch = false;
        final Entry entry;
        synchronized (inFlight) {
            Entry e = inFlight.get(id);
            if (e == null) {
                e = new Entry();
                inFlight.put(id, e);
            }
            entry = e;
            if (cb != null) e.callbacks.add(cb);
            if (userInitiated) {
                // A manual tap always gets its own fast lane, even if a slow auto request is
                // already running for the same tweet. This is what prevents "正在翻译…" stalls.
                if (!e.manualRunning) {
                    e.manualRunning = true;
                    launch = true;
                }
            } else if (!e.autoRunning && !e.manualRunning) {
                e.autoRunning = true;
                launch = true;
            }
        }
        if (!launch) return;
        t.translating = true;
        final String text = t.text;
        LogBus.add("translate start id=" + id + " len=" + text.length() + (userInitiated ? " (manual)" : " (auto)"));
        final boolean manualTask = userInitiated;
        Runnable task = () -> {
            String error = null;
            String translated = null;
            String src = "";
            long started = System.currentTimeMillis();
            try {
                List<String> chunks = splitChunks(text.trim());
                StringBuilder all = new StringBuilder();
                for (int i = 0; i < chunks.size(); i++) {
                    String[] res = translateChunkWithRetry(chunks.get(i), id, i + 1, chunks.size(), manualTask);
                    all.append(res[0]);
                    if (i == 0) src = res[1] == null ? "" : res[1];
                }
                translated = all.toString().trim();
                if (translated.isEmpty()) throw new IllegalStateException("empty result");
            } catch (Throwable e) {
                error = friendlyError(e);
                if (!manualTask && e instanceof HttpStatusException && ((HttpStatusException) e).code == 429) {
                    synchronized (this) {
                        autoPauseUntil = Math.max(autoPauseUntil, System.currentTimeMillis() + 60_000L);
                    }
                    LogBus.add("translate auto paused 60s after repeated 429");
                }
                LogBus.add("translate fail id=" + id + " after=" + (System.currentTimeMillis() - started)
                        + "ms err=" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + (manualTask ? " (manual)" : " (auto)"));
            }
            final boolean ok = error == null;
            final String fTranslated = translated, fSrc = src, fErr = error;
            List<Callback> waiting = null;
            boolean deliver = false;
            synchronized (inFlight) {
                Entry cur = inFlight.get(id);
                if (cur != entry) {
                    // Stale task from an older round; still cache a late success, never call back twice.
                    if (ok) putCached(id, fTranslated, fSrc);
                    return;
                }
                if (manualTask) cur.manualRunning = false; else cur.autoRunning = false;
                if (!ok && !manualTask && cur.manualRunning && !cur.finished) {
                    // Auto attempt failed while the user's manual fast lane is still running:
                    // let the manual request decide the outcome.
                    LogBus.add("translate auto failure ignored (manual in flight) id=" + id);
                    return;
                }
                if (!cur.finished) {
                    cur.finished = true;
                    deliver = true;
                    waiting = new ArrayList<>(cur.callbacks);
                    inFlight.remove(id);
                    if (!ok && !manualTask) {
                        failBackoff.put(id, System.currentTimeMillis() + AUTO_FAIL_BACKOFF_MS);
                        if (failBackoff.size() > 500) {
                            java.util.Iterator<String> it = failBackoff.keySet().iterator();
                            while (it.hasNext() && failBackoff.size() > 400) { it.next(); it.remove(); }
                        }
                    }
                }
            }
            if (ok) {
                putCached(id, fTranslated, fSrc);
                LogBus.add("translate ok id=" + id + " src=" + fSrc + " len=" + fTranslated.length()
                        + " cost=" + (System.currentTimeMillis() - started) + "ms"
                        + (manualTask ? " (manual)" : " (auto)"));
            }
            if (!deliver || waiting == null) return;
            final List<Callback> fWaiting = waiting;
            main.post(() -> {
                t.translating = false;
                for (Callback c : fWaiting) {
                    try {
                        if (ok) c.onResult(true, fTranslated, fSrc, null);
                        else c.onResult(false, null, null, fErr);
                    } catch (Throwable ignored) {}
                }
            });
        };
        if (userInitiated) manualPool.execute(task); else autoPool.execute(task);
    }

    private static List<String> splitChunks(String text) {
        List<String> out = new ArrayList<>();
        int len = text.length();
        int start = 0;
        while (start < len) {
            int end = Math.min(len, start + MAX_CHUNK);
            if (end < len) {
                int nl = text.lastIndexOf('\n', end);
                if (nl > start + 120) {
                    end = nl + 1;
                } else {
                    int sp = text.lastIndexOf(' ', end);
                    if (sp > start + 120) end = sp + 1;
                    else if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
                }
            }
            if (end <= start) end = Math.min(len, start + MAX_CHUNK);
            out.add(text.substring(start, end));
            start = end;
        }
        return out;
    }

    private static boolean isRetryable(Throwable e) {
        if (e instanceof HttpStatusException) {
            int code = ((HttpStatusException) e).code;
            // Client errors other than timeout/rate-limit will not become valid by retrying.
            return code == 408 || code == 425 || code == 429 || code >= 500;
        }
        return true;
    }

    private long attemptTimeoutMs() {
        int sec = prefs == null ? Prefs.DEF_TRANSLATE_TIMEOUT_SEC : prefs.translateTimeoutSeconds();
        return Math.max(4000L, Math.min(15000L, sec * 1000L));
    }

    private int maxRetries() {
        return prefs == null ? DEFAULT_MAX_RETRIES : prefs.translateMaxRetries();
    }

    /** 全局节流 + 按服务商 429 冷却：某一家被限流时只冷却它自己，下一家仍可立即接管。 */
    private void waitForRequestSlot(String provider) throws InterruptedException {
        long wait;
        synchronized (rateLock) {
            long now = System.currentTimeMillis();
            long cool = providerCooldownUntil.containsKey(provider) ? providerCooldownUntil.get(provider) : 0L;
            long start = Math.max(now, Math.max(nextRequestAt, cool));
            nextRequestAt = start + MIN_REQUEST_GAP_MS;
            wait = start - now;
        }
        if (wait > 0) Thread.sleep(Math.min(wait, 60000L));
    }

    private void applyProviderCooldown(String provider, long cooldownMs) {
        synchronized (rateLock) {
            long until = System.currentTimeMillis() + Math.max(0L, cooldownMs);
            Long old = providerCooldownUntil.get(provider);
            if (old == null || until > old) providerCooldownUntil.put(provider, until);
        }
    }

    private int pickAvailableProvider(int orderOffset) {
        long now = System.currentTimeMillis();
        synchronized (rateLock) {
            for (int i = 0; i < ATTEMPT_ORDER.length; i++) {
                int idx = ATTEMPT_ORDER[(orderOffset + i) % ATTEMPT_ORDER.length];
                String name = PROVIDER_NAMES[idx];
                Long cool = providerCooldownUntil.get(name);
                if (cool == null || cool <= now) return idx;
            }
        }
        return -1;
    }

    private String[] translateChunkWithRetry(String chunk, String id, int chunkNo, int totalChunks,
                                             boolean manualTask) throws Exception {
        Exception last = null;
        final int max = maxRetries();
        final long attemptTimeout = attemptTimeoutMs();
        for (int retry = 0; retry <= max; retry++) {
            long t0 = System.currentTimeMillis();
            int providerIdx = pickAvailableProvider(retry);
            if (providerIdx < 0) {
                LogBus.add("translate all providers cooling id=" + id + " chunk=" + chunkNo + "/" + totalChunks
                        + " at attempt=" + (retry + 1) + "/" + (max + 1)
                        + (manualTask ? " (manual)" : " (auto)"));
                if (last == null) last = new HttpStatusException(429, "all providers cooling", 0);
                break;
            }
            String provider = PROVIDER_NAMES[providerIdx];
            try {
                waitForRequestSlot(provider);
                String[] res = translateChunk(chunk, attemptTimeout, providerIdx);
                if (retry > 0) {
                    LogBus.add("translate retry ok id=" + id + " chunk=" + chunkNo + "/" + totalChunks
                            + " retry=" + retry + "/" + max + " provider=" + provider
                            + " cost=" + (System.currentTimeMillis() - t0) + "ms"
                            + (manualTask ? " (manual)" : " (auto)"));
                }
                return res;
            } catch (Throwable e) {
                last = (e instanceof Exception) ? (Exception) e : new IOException(e);
                boolean retryable = retry < max;
                boolean rateLimited = e instanceof HttpStatusException && ((HttpStatusException) e).code == 429;
                long delay = 0L;
                if (rateLimited) {
                    HttpStatusException h = (HttpStatusException) e;
                    // Google's HTML 429 usually means the exit IP is flagged for a while, not
                    // a 2-second burst: cool it down for 5 minutes and let DeepL take over.
                    boolean google = provider.startsWith("google");
                    long fallback = google ? 300_000L : 30_000L;
                    long serverHint = h.retryAfterMs > 0 ? h.retryAfterMs : 0L;
                    delay = serverHint > 0 ? Math.max(5000L, Math.min(300_000L, serverHint)) : fallback;
                    applyProviderCooldown(provider, delay);
                }
                LogBus.add("translate attempt fail id=" + id + " chunk=" + chunkNo + "/" + totalChunks
                        + " attempt=" + (retry + 1) + "/" + (max + 1) + " provider=" + provider
                        + " cost=" + (System.currentTimeMillis() - t0) + "ms"
                        + " err=" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + (rateLimited ? " [429 cooldown=" + delay + "ms]" : "")
                        + (retryable ? " -> retry " + (retry + 1) + "/" + max : " -> give up")
                        + (manualTask ? " (manual)" : " (auto)"));
                if (!retryable) break;
                if (!rateLimited) {
                    // Avoid retrying the same broken provider immediately; pickAvailableProvider
                    // will move to the next one on the following attempt.
                    applyProviderCooldown(provider, 2000L);
                }
            }
        }
        throw last == null ? new IOException("translation failed") : last;
    }

    private String[] translateChunk(String text, long timeoutMs, int providerIdx) throws Exception {
        switch (providerIdx) {
            case 0:
            case 1:
                return googleChunk(text, timeoutMs, GOOGLE_ENDPOINTS[providerIdx]);
            case 2:
                return deeplChunk(text, timeoutMs);
            case 3:
                return deeplxChunk(text, timeoutMs);
            default:
                throw new IOException("unknown translation provider");
        }
    }

    private String[] googleChunk(String text, long timeoutMs, String endpoint) throws Exception {
        String url = endpoint + "&q=" + URLEncoder.encode(text, "UTF-8");
        String[][] headers = {
                {"User-Agent", TRANSLATE_UA},
                {"Accept", "application/json,text/plain,*/*"}
        };
        String resp = httpRequest(url, "GET", null, headers, timeoutMs);
        return parseResponse(resp);
    }

    private String[] deeplChunk(String text, long timeoutMs) throws Exception {
        JSONObject app = new JSONObject()
                .put("os", "iOS")
                .put("os_version", "26.0")
                .put("app_version", "26.52")
                .put("app_build", "5443737")
                .put("instance_id", DEEPL_INSTANCE_ID);
        // DeepL oneshot is case-sensitive: it expects "zh-Hans", and source_lang must be
        // omitted for auto-detect (sending "auto"/"ZH-HANS" makes it fall back to English).
        JSONObject req = new JSONObject()
                .put("text", new JSONArray().put(text))
                .put("target_lang", "zh-Hans")
                .put("usage_type", "translate")
                .put("app_information", app);
        String[][] headers = {
                {"Content-Type", "application/json"},
                {"Authorization", "None"},
                {"User-Agent", DEEPL_UA},
                {"x-app-os-version", "26.0"},
                {"x-app-instance-id", DEEPL_INSTANCE_ID},
                {"x-app-session-id", DEEPL_SESSION_ID},
                {"Accept", "*/*"},
                {"Accept-Language", "en-US,en;q=0.9"}
        };
        String resp = httpRequest(DEEPL_ENDPOINT, "POST", req.toString(), headers, timeoutMs);
        JSONObject o = new JSONObject(resp);
        JSONArray tr = o.optJSONArray("translations");
        String out = tr != null && tr.length() > 0 && tr.optJSONObject(0) != null
                ? tr.optJSONObject(0).optString("text", "") : "";
        if (out.isEmpty()) {
            int code = o.optInt("code", 0);
            if (code >= 400) throw new HttpStatusException(code, resp.length() > 180 ? resp.substring(0, 180) : resp, 0);
            throw new IllegalStateException("empty deepl response");
        }
        return new String[]{out, ""};
    }

    private String[] deeplxChunk(String text, long timeoutMs) throws Exception {
        JSONObject req = new JSONObject()
                .put("text", text)
                .put("target_lang", "ZH-HANS")
                .put("source_lang", "auto");
        String[][] headers = {
                {"Content-Type", "application/json"},
                {"User-Agent", TRANSLATE_UA},
                {"Accept", "application/json,*/*"}
        };
        String resp = httpRequest(DEEPLX_ENDPOINT, "POST", req.toString(), headers, timeoutMs);
        JSONObject o = new JSONObject(resp);
        int code = o.optInt("code", 200);
        if (code != 200) {
            throw new HttpStatusException(code, resp.length() > 180 ? resp.substring(0, 180) : resp, 0);
        }
        String out = o.optString("data", "");
        if (out.isEmpty() && o.optJSONArray("data") != null) {
            JSONArray arr = o.optJSONArray("data");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) sb.append(arr.optString(i, ""));
            out = sb.toString();
        }
        if (out.isEmpty()) throw new IllegalStateException("empty deeplx response");
        return new String[]{out, ""};
    }

    private String httpRequest(String url, String method, String body, String[][] headers, long timeoutMs) throws Exception {
        HttpURLConnection c = null;
        ScheduledFuture<?> killer = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod(method);
            c.setInstanceFollowRedirects(true);
            long cap = Math.max(400L, Math.min(15000L, timeoutMs));
            c.setConnectTimeout((int) Math.min(CONNECT_TIMEOUT_MS, cap));
            c.setReadTimeout((int) Math.min(READ_TIMEOUT_MS, cap));
            if (headers != null) {
                for (String[] h : headers) {
                    if (h != null && h.length >= 2) c.setRequestProperty(h[0], h[1]);
                }
            }
            byte[] payload = null;
            if ("POST".equals(method) && body != null) {
                payload = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(payload.length);
            }
            final HttpURLConnection fc = c;
            killer = watchdog.schedule(() -> {
                try { fc.disconnect(); } catch (Throwable ignored) {}
            }, cap, TimeUnit.MILLISECONDS);
            if (payload != null) {
                try (OutputStream os = c.getOutputStream()) {
                    os.write(payload);
                }
            }
            int code = c.getResponseCode();
            if (code != 200) {
                long retryAfterMs = parseRetryAfterMs(c.getHeaderField("Retry-After"));
                String snippet = "";
                try (InputStream es = c.getErrorStream()) {
                    if (es != null) {
                        snippet = readAll(es);
                        if (snippet.length() > 180) snippet = snippet.substring(0, 180);
                    }
                } catch (Throwable ignored) {}
                throw new HttpStatusException(code, snippet, retryAfterMs);
            }
            try (InputStream in = c.getInputStream()) {
                return readAll(in);
            }
        } finally {
            if (killer != null) killer.cancel(false);
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static long parseRetryAfterMs(String value) {
        if (value == null || value.trim().isEmpty()) return 0L;
        try {
            long sec = Long.parseLong(value.trim());
            return sec > 0 ? Math.min(60_000L, sec * 1000L) : 0L;
        } catch (Throwable ignored) {}
        try {
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
                    "EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US);
            java.util.Date d = fmt.parse(value.trim());
            if (d != null) return Math.max(0L, Math.min(60_000L, d.getTime() - System.currentTimeMillis()));
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static String[] parseResponse(String body) throws Exception {
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.isEmpty()) throw new IllegalStateException("empty response");
        StringBuilder sb = new StringBuilder();
        String src = "";
        if (trimmed.startsWith("{")) {
            JSONObject o = new JSONObject(trimmed);
            JSONArray sents = o.optJSONArray("sentences");
            if (sents != null) {
                for (int i = 0; i < sents.length(); i++) {
                    JSONObject s = sents.optJSONObject(i);
                    if (s != null) sb.append(s.optString("trans", ""));
                }
            }
            src = o.optString("src", "");
        } else if (trimmed.startsWith("[")) {
            JSONArray arr = new JSONArray(trimmed);
            JSONArray sents = arr.optJSONArray(0);
            if (sents != null) {
                for (int i = 0; i < sents.length(); i++) {
                    JSONArray s = sents.optJSONArray(i);
                    if (s != null) sb.append(s.optString(0, ""));
                }
            }
            src = arr.optString(2, "");
        }
        if (sb.length() == 0) throw new IllegalStateException("unparseable response");
        return new String[]{sb.toString(), src};
    }

    private static String friendlyError(Throwable e) {
        String msg = e.getMessage() == null ? "" : String.valueOf(e.getMessage());
        String low = msg.toLowerCase();
        if (e instanceof HttpStatusException) {
            HttpStatusException h = (HttpStatusException) e;
            if (h.code == 429) return "请求过于频繁（HTTP 429），已自动退避，请稍后重试";
            if (h.code == 403) return "翻译服务拒绝访问（HTTP 403）";
            return "翻译服务返回 HTTP " + h.code;
        }
        if (e instanceof SocketTimeoutException || low.contains("timeout") || low.contains("timed out")) {
            return "请求超时，当前网络可能无法访问翻译服务";
        }
        if (e instanceof UnknownHostException) return "域名解析失败，请检查网络";
        if (low.contains("cancel") || low.contains("closed") || low.contains("disconnect") || low.contains("socket")) {
            return "网络连接中断或超时";
        }
        if (e instanceof org.json.JSONException) return "翻译结果解析失败";
        return "翻译失败（" + e.getClass().getSimpleName() + "）";
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static class HttpStatusException extends IOException {
        final int code;
        final String snippet;
        final long retryAfterMs;
        HttpStatusException(int code, String snippet, long retryAfterMs) {
            super("HTTP " + code + (snippet == null || snippet.isEmpty() ? "" : " " + snippet));
            this.code = code;
            this.snippet = snippet;
            this.retryAfterMs = retryAfterMs;
        }
    }

    // ---------------- cache ----------------

    private synchronized String[] getCached(String id) {
        if (id == null || id.isEmpty()) return null;
        String[] v = cache.get(id);
        if (v == null || v.length < 2 || v[0] == null) return null;
        return v;
    }

    private synchronized void putCached(String id, String text, String src) {
        if (id == null || id.isEmpty()) return;
        cache.put(id, new String[]{text, src == null ? "" : src});
        saveCacheLocked();
    }

    private void loadCache() {
        try {
            if (!cacheFile.exists()) return;
            String raw;
            try (FileInputStream in = new FileInputStream(cacheFile)) {
                raw = readAll(in);
            }
            JSONObject o = new JSONObject(raw);
            synchronized (this) {
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject v = o.optJSONObject(k);
                    if (v != null) {
                        String tv = v.optString("t", "");
                        // Drop r5.3 cache entries produced with the wrong DeepL target lang (English).
                        if (hasCjk(tv)) cache.put(k, new String[]{tv, v.optString("l", "")});
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void saveCacheLocked() {
        try {
            JSONObject o = new JSONObject();
            synchronized (this) {
                for (Map.Entry<String, String[]> e : cache.entrySet()) {
                    JSONObject v = new JSONObject();
                    v.put("t", e.getValue()[0]);
                    v.put("l", e.getValue()[1]);
                    o.put(e.getKey(), v);
                }
            }
            File tmp = new File(cacheFile.getAbsolutePath() + ".tmp");
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                w.write(o.toString());
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(cacheFile);
        } catch (Throwable ignored) {}
    }
}