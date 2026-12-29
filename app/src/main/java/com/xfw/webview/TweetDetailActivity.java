package com.xfw.webview;


import com.xfw.webview.util.XfwToast;
import com.xfw.webview.util.ThemeManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.xfw.webview.data.DemoContent;
import com.xfw.webview.data.FeedStore;
import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.net.OfflineNetworkMonitor;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.ui.TweetAdapter;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.TranslationService;
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Native tweet detail screen: focal post + replies, all rendered natively. */
public class TweetDetailActivity extends AppCompatActivity implements TweetAdapter.Listener, EngineBus.DetailListener {

    private FeedStore store;
    private OfflineStore offlineStore;
    private Prefs prefs;
    private EngineController engine;
    private final Handler main = new Handler(Looper.getMainLooper());

    private SwipeRefreshLayout detailRefresh;
    private RecyclerView detailList;
    private TweetAdapter adapter;
    private EditText replyInput;
    private TextView btnReplySend;
    private View btnBack, btnDetailRefresh, btnDetailDelete, replyBar;
    private boolean offlineMode = false;
    private boolean demoMode = false;
    private boolean manualCacheMode = false;
    private boolean offlineTopLevel = false;
    private boolean offlineDetailComplete = true;
    private boolean offlineNeedsOnlineFallback = false;
    private boolean offlineDetailFetched = false;
    private boolean awaitingOnlineFallback = false;
    private int offlineFallbackSeq = 0;
    private int offlineFallbackRetries = 0;
    private boolean netMonitorAcquired = false;
    private final Runnable netChangeListener = () -> runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        updateOfflineReplyBar();
        if (!offlineMode) return;
        if (OfflineNetworkMonitor.hasConnectivity(this)) {
            maybeFetchOnlineDetailFallback();
            OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), null);
        }
    });

    private String focalId = "";
    private Tweet focal;
    private final List<Tweet> items = new ArrayList<>();
    private String bottomCursor = "";
    private boolean loading = false;
    private boolean loadingMore = false;
    private long lastBottomRefreshAt = 0L;
    private int loadSeq = 0;
    private int loadMoreSeq = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_detail);
        store = new FeedStore(this);
        manualCacheMode = getIntent().getBooleanExtra("manual_cache_mode", false);
        offlineStore = manualCacheMode ? OfflineStore.manual(this) : new OfflineStore(this);
        prefs = new Prefs(this);
        engine = EngineBus.getEngine();
        offlineMode = getIntent().getBooleanExtra("offline_mode", false);
        demoMode = getIntent().getBooleanExtra("demo_mode", false);

        // Initial tweet passed from the list.
        try {
            String raw = getIntent().getStringExtra("tweet_json");
            if (raw != null) focal = Tweet.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {}
        if (focal == null) {
            XfwToast.show(this, "帖子数据无效");
            finish();
            return;
        }
        focalId = focal.id;

        detailRefresh = findViewById(R.id.detailRefresh);
        detailList = findViewById(R.id.detailList);
        replyInput = findViewById(R.id.replyInput);
        btnReplySend = findViewById(R.id.btnReplySend);
        btnBack = findViewById(R.id.btnBack);
        btnDetailRefresh = findViewById(R.id.btnDetailRefresh);
        btnDetailDelete = findViewById(R.id.btnDetailDelete);
        replyBar = findViewById(R.id.replyBar);

        adapter = new TweetAdapter(this);
        adapter.setBigHeader(true);
        adapter.setBigHeaderPosition(0);
        detailList.setLayoutManager(new LinearLayoutManager(this));
        detailList.setAdapter(adapter);
        detailList.setItemAnimator(null);

        items.add(focal);
        adapter.setItems(items);

        if (offlineMode) {
            // 独立离线详情：只读取 OfflineStore，绝不接触主界面 FeedStore，也不自动联网刷新。
            OfflineStore.Data allOffline = offlineStore.load();
            for (Tweet ot : allOffline.tweets) {
                if (ot != null && focalId.equals(ot.id)) {
                    offlineTopLevel = true;
                    break;
                }
            }
            OfflineStore.Detail od = allOffline.details.get(focalId);
            if (od != null) {
                if (od.focal != null) {
                    focal = od.focal;
                    items.set(0, focal);
                }
                if (od.replies != null) {
                    Set<String> seen = new HashSet<>();
                    seen.add(focalId);
                    for (Tweet r : od.replies) {
                        if (r != null && r.id != null && seen.add(r.id)) items.add(r);
                    }
                }
            }
            offlineDetailComplete = od != null && od.complete;
            // Local detail is missing / incomplete: still show local first, then fetch online in
            // the background only when connectivity is confirmed (no silent lock to offline).
            offlineNeedsOnlineFallback = od == null || !od.complete || od.focal == null
                    || od.replies == null || od.replies.isEmpty();
            adapter.setItems(items);
            adapter.pauseAutoplay();
            btnDetailRefresh.setVisibility(View.GONE);
            btnDetailDelete.setVisibility(offlineTopLevel ? View.VISIBLE : View.GONE);
            detailRefresh.setEnabled(false);
            detailRefresh.setOnRefreshListener(() -> detailRefresh.setRefreshing(false));
            updateOfflineReplyBar();
            btnDetailDelete.setOnClickListener(v -> confirmOfflineDelete());
            XfwToast.show(this, manualCacheMode ? "手动缓存 · 仅显示本地缓存内容"
                    : "离线缓存模式 · 仅显示本地缓存内容");
        } else if (demoMode) {
            // 演示详情：免登录、不读写 FeedStore / OfflineStore，不请求 X 接口。
            demoMode = true;
            List<Tweet> demoReplies = DemoContent.repliesFor(focal);
            Set<String> seen = new HashSet<>();
            seen.add(focalId);
            for (Tweet r : demoReplies) {
                if (r != null && r.id != null && seen.add(r.id)) items.add(r);
            }
            adapter.setItems(items);
            btnDetailRefresh.setVisibility(View.GONE);
            btnDetailDelete.setVisibility(View.GONE);
            detailRefresh.setEnabled(false);
            detailRefresh.setOnRefreshListener(() -> detailRefresh.setRefreshing(false));
            replyInput.setHint("回复这条示例帖（仅本地追加）…");
            XfwToast.show(this, "演示模式 · 本地示例帖子");
        } else {
            // 普通详情：沿用原来的 FeedStore 缓存与联网刷新逻辑。
            FeedStore.DetailCache cached = store.loadDetail(focalId);
            if (cached.focal != null) {
                focal = cached.focal;
                items.set(0, focal);
                bottomCursor = cached.bottomCursor == null ? "" : cached.bottomCursor;
                if (!cached.replies.isEmpty()) {
                    items.addAll(cached.replies);
                }
                adapter.setItems(items);
                autoTranslateList(items);
            }
            btnDetailRefresh.setOnClickListener(v -> refreshDetail());
            detailRefresh.setOnRefreshListener(this::refreshDetail);
        }

        btnBack.setOnClickListener(v -> finish());
        detailRefresh.setColorSchemeColors(ThemeManager.accent(this));
        detailRefresh.setProgressBackgroundColorSchemeColor(ThemeManager.surface(this));
        btnReplySend.setOnClickListener(v -> sendReply());

        detailList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (offlineMode || demoMode || dy < 0 || loading || loadingMore) return;
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm == null) return;
                int last = lm.findLastVisibleItemPosition();
                if (last >= items.size() - 3) {
                    if (bottomCursor.isEmpty()) {
                        long now = System.currentTimeMillis();
                        if (now - lastBottomRefreshAt > 6000) {
                            lastBottomRefreshAt = now;
                            LogBus.add("detail bottom reached without cursor; refreshing");
                            refreshDetail();
                        }
                    } else {
                        loadMoreReplies();
                    }
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (offlineMode || demoMode || newState != RecyclerView.SCROLL_STATE_IDLE) return;
                if (!rv.canScrollVertically(1)) {
                    if (bottomCursor.isEmpty()) {
                        long now = System.currentTimeMillis();
                        if (!loading && now - lastBottomRefreshAt > 6000) {
                            lastBottomRefreshAt = now;
                            refreshDetail();
                        }
                    } else if (!loadingMore) {
                        loadMoreReplies();
                    }
                }
            }
        });

        EngineBus.setDetailListener(this);

        if (getIntent().getBooleanExtra("focus_reply", false)
                && (!offlineMode || prefs.offlineInteractions()
                || OfflineNetworkMonitor.hasConnectivity(this))) {
            replyInput.requestFocus();
            replyInput.postDelayed(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(replyInput, InputMethodManager.SHOW_IMPLICIT);
            }, 250);
        }

        // Fetch fresh details from the background engine (offline/demo never auto-refreshes).
        if (!offlineMode && !demoMode) detailRefresh.post(this::refreshDetail);
    }

    private void updateOfflineReplyBar() {
        if (!offlineMode || replyBar == null) return;
        boolean canInteract = prefs.offlineInteractions() || OfflineNetworkMonitor.hasConnectivity(this);
        replyBar.setVisibility(canInteract ? View.VISIBLE : View.GONE);
    }

    /**
     * Offline detail is always shown first. Only when the local record is missing/incomplete and
     * connectivity is available do we fetch the live detail as a fallback; local data is kept and
     * the fallback result is merged in memory without overwriting the offline archive.
     */
    private void maybeFetchOnlineDetailFallback() {
        if (!offlineMode || offlineDetailFetched || awaitingOnlineFallback || !offlineNeedsOnlineFallback) return;
        if (isFinishing() || isDestroyed()) return;
        if (!OfflineNetworkMonitor.hasConnectivity(this)) return;
        if (engine == null) engine = EngineBus.getEngine();
        if (engine == null || !engine.isHookReady()) {
            if (offlineFallbackRetries < 4) {
                offlineFallbackRetries++;
                LogBus.add("offline detail fallback waiting engine: " + focalId + " retry=" + offlineFallbackRetries);
                main.postDelayed(this::maybeFetchOnlineDetailFallback, 1500);
            }
            return;
        }
        awaitingOnlineFallback = true;
        offlineFallbackRetries = 0;
        final int seq = ++offlineFallbackSeq;
        LogBus.add("offline detail fallback online: " + focalId);
        try {
            engine.fetchDetail(focalId, null, (ok, err, method) -> main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!ok && offlineFallbackSeq == seq) {
                    awaitingOnlineFallback = false;
                    LogBus.add("offline detail fallback request failed: " + err);
                }
            }));
        } catch (Throwable t) {
            awaitingOnlineFallback = false;
            LogBus.add("offline detail fallback error: " + t);
            return;
        }
        main.postDelayed(() -> {
            if (offlineFallbackSeq == seq && awaitingOnlineFallback) {
                awaitingOnlineFallback = false;
                LogBus.add("offline detail fallback timeout: " + focalId);
            }
        }, 25000);
    }

    private void handleOfflineOnlinePayload(JSONObject payload) {
        if (payload == null) { awaitingOnlineFallback = false; return; }
        String fid = payload.optString("focalId", "");
        if (!fid.isEmpty() && !fid.equals(focalId)) return;
        if (fid.isEmpty() && !containsTweet(payload, focalId)) return;
        JSONArray arr = payload.optJSONArray("tweets");
        if (arr == null) { awaitingOnlineFallback = false; return; }
        List<Tweet> tweets = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) tweets.add(Tweet.fromJson(o));
        }
        Tweet newFocal = null;
        List<Tweet> onlineReplies = new ArrayList<>();
        for (Tweet t : tweets) {
            if (t == null || t.id == null) continue;
            if (t.id.equals(focalId)) newFocal = t;
            else onlineReplies.add(t);
        }
        if (newFocal == null && onlineReplies.isEmpty()) {
            awaitingOnlineFallback = false;
            return;
        }
        if (newFocal != null) focal = newFocal;
        Set<String> seen = new HashSet<>();
        seen.add(focalId);
        List<Tweet> merged = new ArrayList<>();
        // Keep local/pending replies first, then append missing replies from the live payload.
        for (int i = 1; i < items.size(); i++) {
            Tweet r = items.get(i);
            if (r != null && r.id != null && seen.add(r.id)) merged.add(r);
        }
        for (Tweet r : onlineReplies) {
            if (r != null && r.id != null && seen.add(r.id)) merged.add(r);
        }
        items.clear();
        items.add(focal);
        items.addAll(merged);
        adapter.setItems(items);
        awaitingOnlineFallback = false;
        offlineDetailFetched = true;
        offlineFallbackSeq++;
        loading = false;
        detailRefresh.setRefreshing(false);
        LogBus.add("offline detail online fallback applied: replies=" + merged.size()
                + " focalUpdated=" + (newFocal != null));
    }

    private void refreshDetail() {
        if (offlineMode || demoMode) {
            detailRefresh.setRefreshing(false);
            return;
        }
        if (engine == null) {
            detailRefresh.setRefreshing(false);
            XfwToast.show(this, "后台引擎未就绪");
            return;
        }
        if (loading) {
            detailRefresh.setRefreshing(true);
            return;
        }
        loading = true;
        loadingMore = false;
        detailRefresh.setRefreshing(true);
        final int seq = ++loadSeq;
        engine.fetchDetail(focalId, null, (ok, err, method) -> {
            if (!ok && loading && seq == loadSeq) {
                loading = false;
                detailRefresh.setRefreshing(false);
                XfwToast.show(this, "加载评论失败：" + err);
            }
        });
        main.postDelayed(() -> {
            if (loading && seq == loadSeq) {
                loading = false;
                detailRefresh.setRefreshing(false);
            }
        }, 15000);
    }

    private void loadMoreReplies() {
        if (offlineMode || demoMode || engine == null || bottomCursor.isEmpty()) return;
        final int seq = ++loadMoreSeq;
        loadingMore = true;
        engine.fetchDetail(focalId, bottomCursor, (ok, err, method) -> {
            if (seq != loadMoreSeq) return;
            if (!ok) {
                loadingMore = false;
                XfwToast.show(this, "加载更多失败：" + err);
                if (err != null && err.contains("没有更多内容")) {
                    long now = System.currentTimeMillis();
                    if (now - lastBottomRefreshAt > 6000) {
                        lastBottomRefreshAt = now;
                        refreshDetail();
                    }
                }
            }
        });
        main.postDelayed(() -> {
            if (seq == loadMoreSeq) loadingMore = false;
        }, 25000);
    }

    @Override
    public void onDetailPayload(JSONObject payload) {
        if (demoMode) return;
        if (offlineMode) {
            if (!awaitingOnlineFallback) return;
            handleOfflineOnlinePayload(payload);
            return;
        }
        String fid = payload.optString("focalId", "");
        if (!fid.isEmpty() && !fid.equals(focalId)) {
            // Also support payload without focalId matching when the focal tweet is in the payload.
            if (!containsTweet(payload, focalId)) return;
        }
        boolean append = payload.optBoolean("append", false);
        if (append && !loadingMore) return;
        List<Tweet> tweets = new ArrayList<>();
        JSONArray arr = payload.optJSONArray("tweets");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) tweets.add(Tweet.fromJson(o));
            }
        }
        Tweet newFocal = null;
        List<Tweet> replies = new ArrayList<>();
        for (Tweet t : tweets) {
            if (t.id.equals(focalId)) newFocal = t;
            else replies.add(t);
        }
        boolean emptyAppend = false;
        List<Tweet> appendAdded = new ArrayList<>();
        if (append) {
            Set<String> existing = new HashSet<>();
            for (Tweet t : items) existing.add(t.id);
            for (Tweet r : replies) if (existing.add(r.id)) appendAdded.add(r);
            if (!appendAdded.isEmpty()) {
                items.addAll(appendAdded);
                adapter.appendItems(appendAdded);
            } else {
                emptyAppend = true;
            }
        } else {
            if (newFocal != null) focal = newFocal;
            Set<String> seen = new HashSet<>();
            seen.add(focalId);
            List<Tweet> fresh = new ArrayList<>();
            for (Tweet r : replies) if (seen.add(r.id)) fresh.add(r);
            items.clear();
            items.add(focal);
            items.addAll(fresh);
            adapter.setItems(items);
        }
        String bc = payload.optString("bottomCursor", "");
        String prevCursor = bottomCursor;
        if (append) {
            // 追加页没有新游标或没有新增且游标没前进，视为已到底，避免触底无限请求
            if (bc.isEmpty() || (emptyAppend && bc.equals(prevCursor))) bottomCursor = "";
            else bottomCursor = bc;
        } else if (!bc.isEmpty()) {
            bottomCursor = bc;
        }
        loading = false;
        loadingMore = false;
        loadSeq++;
        detailRefresh.setRefreshing(false);
        store.saveDetail(focalId, focal, new ArrayList<>(items.subList(1, items.size())), bottomCursor);
        autoTranslateList(append ? appendAdded : new ArrayList<>(items));
        LogBus.add("detail payload: total=" + items.size() + " append=" + append
                + " hasMore=" + !bottomCursor.isEmpty());
        if (emptyAppend) {
            XfwToast.show(this, bottomCursor.isEmpty() ? "已加载全部评论" : "本页没有新评论");
        }
    }

    private boolean containsTweet(JSONObject payload, String id) {
        JSONArray arr = payload.optJSONArray("tweets");
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id", ""))) return true;
        }
        return false;
    }

    private void sendReply() {
        final String txt = replyInput.getText().toString().trim();
        if (txt.isEmpty()) {
            XfwToast.show(this, R.string.reply_empty);
            return;
        }
        if (demoMode) {
            sendDemoReply(txt);
            return;
        }
        if (offlineMode) {
            sendOfflineReply(txt);
            return;
        }
        if (engine == null) {
            XfwToast.show(this, "后台引擎未就绪");
            return;
        }
        btnReplySend.setEnabled(false);
        engine.reply(focalId, txt, (ok, err, method) -> {
            btnReplySend.setEnabled(true);
            if (ok) {
                XfwToast.show(this, R.string.reply_sent);
                replyInput.setText("");
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(replyInput.getWindowToken(), 0);
                main.postDelayed(this::refreshDetail, 1500);
            } else {
                XfwToast.show(this, "回复失败：" + err);
            }
        });
    }

    private void sendOfflineReply(String txt) {
        boolean connected = OfflineNetworkMonitor.hasConnectivity(this);
        if (!connected && !prefs.offlineInteractions()) {
            XfwToast.show(this, R.string.offline_comment_disabled);
            return;
        }
        final String localId = OfflineActionQueue.enqueueReply(this, focalId, txt);
        if (localId == null) {
            XfwToast.show(this, R.string.offline_queue_full);
            return;
        }
        Tweet local = new Tweet();
        local.id = localId;
        local.text = txt;
        local.name = getString(R.string.offline_local_pending_name);
        local.screenName = "";
        local.createdAt = java.time.Instant.now().toString();
        items.add(local);
        adapter.appendItems(Collections.singletonList(local));
        focal.replyCount = Math.max(0, focal.replyCount + 1);
        notifyChanged(focal);
        persistOffline();
        replyInput.setText("");
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(replyInput.getWindowToken(), 0);
        XfwToast.show(this, R.string.offline_reply_queued);
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), null);
    }

    private void sendDemoReply(String txt) {
        Tweet local = new Tweet();
        local.id = "demo-local-" + System.currentTimeMillis();
        local.conversationId = focalId;
        local.inReplyToTweetId = focalId;
        local.inReplyToScreenName = focal == null ? "" : focal.screenName;
        local.text = txt;
        local.name = "演示访客";
        local.screenName = "demo_guest";
        local.avatar = "asset:///demo/demo_avatar_chenxi.jpg";
        local.createdAt = java.time.Instant.now().toString();
        local.lang = "zh";
        items.add(local);
        adapter.appendItems(Collections.singletonList(local));
        if (focal != null) {
            focal.replyCount = Math.max(0, focal.replyCount + 1);
            notifyChanged(focal);
        }
        replyInput.setText("");
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(replyInput.getWindowToken(), 0);
        XfwToast.show(this, "演示模式：回复已追加到本地列表");
    }

    private void confirmOfflineDelete() {
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(manualCacheMode ? R.string.manual_delete_title : R.string.offline_delete_title)
                .setMessage(manualCacheMode ? R.string.manual_delete_msg : R.string.offline_delete_msg)
                .setPositiveButton(R.string.offline_clean_confirm, (d, w) -> deleteCurrentOffline())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteCurrentOffline() {
        if (manualCacheMode && ManualCacheManager.get(this).isRunning()) {
            XfwToast.show(this, R.string.manual_busy_delete);
            return;
        }
        boolean removed = offlineStore.deleteTweet(focalId);
        if (!removed) {
            XfwToast.show(this, manualCacheMode ? "未找到这条手动缓存" : "未找到这条离线缓存");
            return;
        }
        boolean alsoInOther = false;
        try {
            OfflineStore other = manualCacheMode ? new OfflineStore(this) : OfflineStore.manual(this);
            alsoInOther = other.loadDetail(focalId) != null;
        } catch (Throwable ignored) {}
        if (!alsoInOther) {
            OfflineActionQueue.removeForTweets(this, Collections.singletonList(focalId));
        }
        cleanupOfflineImages();
        XfwToast.show(this, manualCacheMode ? R.string.manual_delete_done : R.string.offline_delete_done);
        finish();
    }

    private void cleanupOfflineImages() {
        // 默认缓存与手动缓存共用媒体目录，统一按两边剩余引用清理，避免误删另一空间资源。
        OfflineCacheManager.get(this).cleanupOrphanImages(offlineStore.load(), manualCacheMode);
    }

    private static void collectOfflineMediaUrls(Tweet t, Set<String> out, boolean includeAuthor) {
        if (t == null) return;
        if (includeAuthor && t.avatar != null && !t.avatar.isEmpty()) out.add(t.avatar);
        collectOwnMedia(t, out);
        if (t.quoted != null) {
            if (includeAuthor && t.quoted.avatar != null && !t.quoted.avatar.isEmpty()) out.add(t.quoted.avatar);
            collectOwnMedia(t.quoted, out);
        }
    }

    private static void collectOwnMedia(Tweet t, Set<String> out) {
        if (t == null || t.media == null) return;
        for (Tweet.Media m : t.media) {
            if (m == null) continue;
            if (m.thumb != null && !m.thumb.isEmpty()) out.add(m.thumb);
            else if (m.url != null && !m.url.isEmpty() && !"video".equalsIgnoreCase(m.type)
                    && !"gif".equalsIgnoreCase(m.type) && !"animated_gif".equalsIgnoreCase(m.type)) out.add(m.url);
        }
    }

    // ---------------- TweetAdapter.Listener ----------------

    @Override
    public void onOpen(Tweet t) {
        if (t != null && t.isUser) { onProfile(t); return; }
        if (t.id != null && t.id.equals(focalId)) return;
        Intent i = new Intent(this, TweetDetailActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        if (offlineMode) i.putExtra("offline_mode", true);
        if (manualCacheMode) i.putExtra("manual_cache_mode", true);
        if (demoMode) i.putExtra("demo_mode", true);
        startActivity(i);
    }

    @Override
    public void onProfile(Tweet t) {
        if (t == null) return;
        String sn = t.screenName == null ? "" : t.screenName.trim();
        if (sn.isEmpty()) {
            XfwToast.show(this, "这条内容未保存作者信息");
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra(ProfileActivity.EXTRA_SCREEN_NAME, sn);
        if (demoMode) i.putExtra("demo_mode", true);
        ProfileActivity.putSeedExtras(i, t);
        startActivity(i);
    }

    @Override
    public void onLike(Tweet t) {
        toggle(t, "like", !t.favorited);
    }

    @Override
    public void onRetweet(Tweet t) {
        toggle(t, "retweet", !t.retweeted);
    }

    @Override
    public void onBookmark(Tweet t) {
        toggle(t, "bookmark", !t.bookmarked);
    }

    private void toggle(final Tweet t, final String kind, final boolean want) {
        if (offlineMode) {
            toggleOffline(t, kind, want);
            return;
        }
        if (demoMode) {
            applyLocal(t, kind, want);
            notifyChanged(t);
            return; // 演示：只改本地内存状态
        }
        applyLocal(t, kind, want);
        notifyChanged(t);
        persist();
        if (engine == null) {
            applyLocal(t, kind, !want);
            notifyChanged(t);
            return;
        }
        if ("like".equals(kind)) engine.like(t.id, want, (ok, err, method) -> revertIfFailed(t, kind, want, ok, err));
        else if ("retweet".equals(kind)) engine.retweet(t.id, want, (ok, err, method) -> revertIfFailed(t, kind, want, ok, err));
        else if ("bookmark".equals(kind)) engine.bookmark(t.id, want, (ok, err, method) -> revertIfFailed(t, kind, want, ok, err));
    }

    private void toggleOffline(Tweet t, String kind, boolean want) {
        if (t == null || t.id == null) return;
        boolean connected = OfflineNetworkMonitor.hasConnectivity(this);
        if (!"like".equals(kind) && !"bookmark".equals(kind)) {
            XfwToast.show(this, R.string.offline_only_like_reply);
            return;
        }
        if (!connected) {
            // No connectivity: original offline rule — only like is accepted, and only when the
            // "offline interactions" switch is on; never fall back online.
            if (!"like".equals(kind)) {
                XfwToast.show(this, R.string.offline_only_like_reply);
                return;
            }
            if (!prefs.offlineInteractions()) {
                XfwToast.show(this, R.string.offline_like_disabled);
                return;
            }
        }
        applyLocal(t, kind, want);
        notifyChanged(t);
        persistOffline();
        boolean queued = "bookmark".equals(kind)
                ? OfflineActionQueue.enqueueBookmark(this, t.id, want)
                : OfflineActionQueue.enqueueLike(this, t.id, want);
        if (!queued) {
            applyLocal(t, kind, !want);
            notifyChanged(t);
            persistOffline();
            XfwToast.show(this, R.string.offline_queue_full);
            return;
        }
        offlineStore.updateTweetAction(t.id, kind, want);
        XfwToast.show(this, "bookmark".equals(kind) ? "已收藏并加入同步队列" : "已点赞并加入同步队列");
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), null);
    }

    private void revertIfFailed(Tweet t, String kind, boolean want, boolean ok, String err) {
        if (!ok) {
            applyLocal(t, kind, !want);
            notifyChanged(t);
            persist();
            XfwToast.show(this, getString(R.string.action_failed,
                    (err != null && err.contains("缺少接口编号")) ? getString(R.string.action_need_api) : err));
        }
    }

    private void applyLocal(Tweet t, String kind, boolean want) {
        if ("like".equals(kind)) {
            if (t.favorited != want) {
                t.favorited = want;
                t.likeCount = Math.max(0, t.likeCount + (want ? 1 : -1));
            }
        } else if ("retweet".equals(kind)) {
            if (t.retweeted != want) {
                t.retweeted = want;
                t.retweetCount = Math.max(0, t.retweetCount + (want ? 1 : -1));
            }
        } else if ("bookmark".equals(kind)) {
            if (t.bookmarked != want) {
                t.bookmarked = want;
                t.bookmarkCount = Math.max(0, t.bookmarkCount + (want ? 1 : -1));
            }
        }
    }

    private void notifyChanged(Tweet t) {
        int p = adapter.indexOfId(t.id);
        if (p >= 0) adapter.notifyItemChanged(p);
    }

    private void persist() {
        if (items.isEmpty()) return;
        if (demoMode) return;
        if (offlineMode) {
            persistOffline();
            return;
        }
        // 普通详情才写入 FeedStore；离线详情永不触碰主界面缓存。
        store.saveDetail(focalId, focal, new ArrayList<>(items.subList(1, items.size())), bottomCursor);
    }

    private void persistOffline() {
        if (items.isEmpty()) return;
        // Preserve the archive completeness flag; a partial local detail must remain eligible for
        // online fallback after a like/bookmark update.
        offlineStore.saveDetail(focalId, focal, new ArrayList<>(items.subList(1, items.size())),
                offlineDetailComplete);
    }

    @Override
    public void onReply(Tweet t) {
        replyInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(replyInput, InputMethodManager.SHOW_IMPLICIT);
    }

    @Override
    public void onMedia(Tweet t, int index) {
        if (t == null || t.media == null || t.media.isEmpty()) return;
        Intent i = new Intent(this, MediaViewerActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("index", index);
        if (offlineMode) i.putExtra("offline_mode", true);
        if (manualCacheMode) i.putExtra("manual_cache_mode", true);
        if (demoMode) i.putExtra("demo_mode", true);
        startActivity(i);
    }

    @Override
    public void onLink(Tweet t, String url) {
        if (url == null || url.isEmpty()) return;
        if (demoMode) {
            XfwToast.show(this, "演示模式不打开外部链接");
            return;
        }
        Intent i = new Intent(this, WebBrowserActivity.class);
        i.putExtra("url", url);
        startActivity(i);
    }

    @Override
    public void onTranslate(Tweet t) {
        if (demoMode) {
            if (t != null && t.translation != null && !t.translation.isEmpty()) {
                t.showTranslation = true;
                notifyChanged(t);
            } else {
                XfwToast.show(this, "演示模式不联网翻译，示例帖已内置译文");
            }
            return;
        }
        if (offlineMode) {
            XfwToast.show(this, "离线缓存模式暂不支持翻译");
            return;
        }
        translateTweet(t, true);
    }

    private void autoTranslateList(List<Tweet> list) {
        if (demoMode) return;
        if (list == null || !prefs.autoTranslate()) return;
        TranslationService ts = TranslationService.get(this);
        if (ts.isAutoPausedGlobally()) return;
        int queued = 0;
        for (Tweet t : list) {
            if (queued >= 3) break;
            if (!t.isUser && TranslationService.isForeign(t)
                    && (t.translation == null || t.translation.isEmpty())
                    && !t.translating
                    && !ts.isAutoBackoff(t.id)) {
                translateTweet(t, false);
                queued++;
            }
        }
    }

    private void translateTweet(final Tweet t, final boolean userInit) {
        if (demoMode) {
            if (t != null && t.translation != null && !t.translation.isEmpty()) {
                t.showTranslation = true;
                notifyChanged(t);
            } else if (userInit) {
                XfwToast.show(this, "演示模式不联网翻译，示例帖已内置译文");
            }
            return;
        }
        if (t == null || t.text == null || t.text.trim().isEmpty()) {
            if (userInit) XfwToast.show(this, "没有可翻译的文字");
            return;
        }
        if (t.translation != null && !t.translation.isEmpty()) {
            t.showTranslation = true;
            notifyChanged(t);
            return;
        }
        if (t.translating && !userInit) return;
        if (userInit) XfwToast.show(this, t.translating ? "正在切换快速翻译…" : "正在翻译…");
        t.translating = true;
        t.translationError = "";
        notifyChanged(t);
        TranslationService.get(this).request(t, userInit, (ok, translated, srcLang, err) -> {
            t.translating = false;
            if (ok) {
                t.translation = translated;
                t.translationLang = srcLang == null ? "" : srcLang;
                t.showTranslation = true;
                t.translationError = "";
            } else {
                t.translationError = err == null ? "未知错误" : err;
                if (userInit) XfwToast.show(this, "翻译失败：" + t.translationError);
            }
            notifyChanged(t);
            persist();
            if (!userInit) {
                main.postDelayed(() -> autoTranslateList(items), 350);
            }
        });
    }

    @Override
    public void onShare(Tweet t) {
        if (demoMode) {
            XfwToast.show(this, "演示模式不分享外部链接");
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, t.statusUrl());
        startActivity(Intent.createChooser(i, getString(R.string.share)));
    }

    @Override
    public void onMore(Tweet t, View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, R.string.open_in_browser);
        menu.getMenu().add(0, 2, 1, R.string.share);
        menu.getMenu().add(0, 3, 2, "复制帖子链接");
        menu.getMenu().add(0, 4, 3, (t.translation != null && !t.translation.isEmpty() && t.showTranslation) ? "隐藏翻译" : "翻译帖子");
        menu.getMenu().add(0, 5, 4, R.string.manual_add_menu);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 5) {
                if (demoMode) XfwToast.show(this, "演示内容已内置，无需手动缓存");
                else ManualCacheManager.cacheFromMenu(TweetDetailActivity.this, t);
                return true;
            } else if (item.getItemId() == 4) {
                if (t.translation != null && !t.translation.isEmpty()) {
                    t.showTranslation = !t.showTranslation;
                    notifyChanged(t);
                    if (!demoMode) persist();
                } else {
                    onTranslate(t);
                }
                return true;
            } else if (item.getItemId() == 1) {
                if (demoMode) {
                    XfwToast.show(this, "演示模式不打开外部链接");
                    return true;
                }
                Intent ib = new Intent(TweetDetailActivity.this, WebBrowserActivity.class);
                ib.putExtra("url", t.statusUrl());
                startActivity(ib);
                return true;
            } else if (item.getItemId() == 2) {
                onShare(t);
                return true;
            } else if (item.getItemId() == 3) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (demoMode) {
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.text == null ? "" : t.text));
                    XfwToast.show(this, "已复制示例帖文案");
                    return true;
                }
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.statusUrl()));
                XfwToast.show(this, "已复制链接");
                return true;
            }
            return false;
        });
        menu.show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (offlineMode) {
            if (!netMonitorAcquired) {
                netMonitorAcquired = true;
                OfflineNetworkMonitor.addListener(netChangeListener);
                OfflineNetworkMonitor.acquire(this);
            }
            updateOfflineReplyBar();
            maybeFetchOnlineDetailFallback();
            if (OfflineNetworkMonitor.hasConnectivity(this)) {
                OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), null);
            }
        }
        if (adapter != null && !offlineMode) adapter.resumeAutoplay();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (offlineMode && netMonitorAcquired) {
            netMonitorAcquired = false;
            OfflineNetworkMonitor.removeListener(netChangeListener);
            OfflineNetworkMonitor.release();
        }
        if (adapter != null) adapter.pauseAutoplay();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (netMonitorAcquired) {
            netMonitorAcquired = false;
            OfflineNetworkMonitor.removeListener(netChangeListener);
            OfflineNetworkMonitor.release();
        }
        if (adapter != null) adapter.pauseAutoplay();
        EngineBus.clearDetailListener(this);
    }
}