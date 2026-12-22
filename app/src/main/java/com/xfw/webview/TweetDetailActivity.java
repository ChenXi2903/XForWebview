package com.xfw.webview;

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

import com.xfw.webview.data.FeedStore;
import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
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
    private boolean offlineTopLevel = false;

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
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_detail);
        store = new FeedStore(this);
        offlineStore = new OfflineStore(this);
        prefs = new Prefs(this);
        engine = EngineBus.getEngine();
        offlineMode = getIntent().getBooleanExtra("offline_mode", false);

        // Initial tweet passed from the list.
        try {
            String raw = getIntent().getStringExtra("tweet_json");
            if (raw != null) focal = Tweet.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {}
        if (focal == null) {
            Toast.makeText(this, "帖子数据无效", Toast.LENGTH_SHORT).show();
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
            adapter.setItems(items);
            adapter.pauseAutoplay();
            btnDetailRefresh.setVisibility(View.GONE);
            btnDetailDelete.setVisibility(offlineTopLevel ? View.VISIBLE : View.GONE);
            detailRefresh.setEnabled(false);
            detailRefresh.setOnRefreshListener(() -> detailRefresh.setRefreshing(false));
            boolean canInteract = prefs.offlineInteractions();
            replyBar.setVisibility(canInteract ? View.VISIBLE : View.GONE);
            btnDetailDelete.setOnClickListener(v -> confirmOfflineDelete());
            Toast.makeText(this, "离线缓存模式 · 仅显示本地缓存内容", Toast.LENGTH_SHORT).show();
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
        detailRefresh.setColorSchemeColors(0xFF1D9BF0);
        detailRefresh.setProgressBackgroundColorSchemeColor(0xFF16181C);
        btnReplySend.setOnClickListener(v -> sendReply());

        detailList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (offlineMode || dy < 0 || loading || loadingMore) return;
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
                if (offlineMode || newState != RecyclerView.SCROLL_STATE_IDLE) return;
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

        if (!offlineMode) EngineBus.setDetailListener(this);

        if (getIntent().getBooleanExtra("focus_reply", false)
                && (!offlineMode || prefs.offlineInteractions())) {
            replyInput.requestFocus();
            replyInput.postDelayed(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(replyInput, InputMethodManager.SHOW_IMPLICIT);
            }, 250);
        }

        // Fetch fresh details from the background engine (offline mode never auto-refreshes).
        if (!offlineMode) detailRefresh.post(this::refreshDetail);
    }

    private void refreshDetail() {
        if (offlineMode) {
            detailRefresh.setRefreshing(false);
            return;
        }
        if (engine == null) {
            detailRefresh.setRefreshing(false);
            Toast.makeText(this, "后台引擎未就绪", Toast.LENGTH_SHORT).show();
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
                Toast.makeText(this, "加载评论失败：" + err, Toast.LENGTH_SHORT).show();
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
        if (offlineMode || engine == null || bottomCursor.isEmpty()) return;
        final int seq = ++loadMoreSeq;
        loadingMore = true;
        engine.fetchDetail(focalId, bottomCursor, (ok, err, method) -> {
            if (seq != loadMoreSeq) return;
            if (!ok) {
                loadingMore = false;
                Toast.makeText(this, "加载更多失败：" + err, Toast.LENGTH_SHORT).show();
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
        }, 12000);
    }

    @Override
    public void onDetailPayload(JSONObject payload) {
        if (offlineMode) return;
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
            Toast.makeText(this, bottomCursor.isEmpty() ? "已加载全部评论" : "本页没有新评论", Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, R.string.reply_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        if (offlineMode) {
            sendOfflineReply(txt);
            return;
        }
        if (engine == null) {
            Toast.makeText(this, "后台引擎未就绪", Toast.LENGTH_SHORT).show();
            return;
        }
        btnReplySend.setEnabled(false);
        engine.reply(focalId, txt, (ok, err, method) -> {
            btnReplySend.setEnabled(true);
            if (ok) {
                Toast.makeText(this, R.string.reply_sent, Toast.LENGTH_SHORT).show();
                replyInput.setText("");
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(replyInput.getWindowToken(), 0);
                main.postDelayed(this::refreshDetail, 1500);
            } else {
                Toast.makeText(this, "回复失败：" + err, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void sendOfflineReply(String txt) {
        if (!prefs.offlineInteractions()) {
            Toast.makeText(this, R.string.offline_comment_disabled, Toast.LENGTH_SHORT).show();
            return;
        }
        final String localId = OfflineActionQueue.enqueueReply(this, focalId, txt);
        if (localId == null) {
            Toast.makeText(this, R.string.offline_queue_full, Toast.LENGTH_SHORT).show();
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
        Toast.makeText(this, R.string.offline_reply_queued, Toast.LENGTH_SHORT).show();
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), null);
    }

    private void confirmOfflineDelete() {
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(R.string.offline_delete_title)
                .setMessage(R.string.offline_delete_msg)
                .setPositiveButton(R.string.offline_clean_confirm, (d, w) -> deleteCurrentOffline())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteCurrentOffline() {
        boolean removed = offlineStore.deleteTweet(focalId);
        if (!removed) {
            Toast.makeText(this, "未找到这条离线缓存", Toast.LENGTH_SHORT).show();
            return;
        }
        OfflineActionQueue.removeForTweets(this, Collections.singletonList(focalId));
        cleanupOfflineImages();
        Toast.makeText(this, R.string.offline_delete_done, Toast.LENGTH_SHORT).show();
        finish();
    }

    private void cleanupOfflineImages() {
        OfflineStore.Data data = offlineStore.load();
        Set<String> keep = new LinkedHashSet<>();
        // 按剩余缓存实际引用的 URL 保留离线图片，避免误删仍被旧帖子引用的头像。
        for (Tweet t : data.tweets) collectOfflineMediaUrls(t, keep, true);
        for (OfflineStore.Detail det : data.details.values()) {
            if (det == null) continue;
            if (det.focal != null) collectOfflineMediaUrls(det.focal, keep, true);
            for (Tweet r : det.replies) collectOfflineMediaUrls(r, keep, true);
        }
        ImageLoader.get(this).retainOnlyOffline(keep);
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
        startActivity(i);
    }

    @Override
    public void onProfile(Tweet t) {
        if (t == null) return;
        String sn = t.screenName == null ? "" : t.screenName.trim();
        if (sn.isEmpty()) {
            Toast.makeText(this, "这条内容未保存作者信息", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra(ProfileActivity.EXTRA_SCREEN_NAME, sn);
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
        if (!"like".equals(kind)) {
            Toast.makeText(this, R.string.offline_only_like_reply, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!prefs.offlineInteractions()) {
            Toast.makeText(this, R.string.offline_like_disabled, Toast.LENGTH_SHORT).show();
            return;
        }
        applyLocal(t, kind, want);
        notifyChanged(t);
        persistOffline();
        boolean queued = OfflineActionQueue.enqueueLike(this, t.id, want);
        if (!queued) {
            applyLocal(t, kind, !want);
            notifyChanged(t);
            persistOffline();
            Toast.makeText(this, R.string.offline_queue_full, Toast.LENGTH_SHORT).show();
            return;
        }
        offlineStore.updateTweetAction(t.id, kind, want);
        Toast.makeText(this, "已点赞并加入同步队列", Toast.LENGTH_SHORT).show();
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), null);
    }

    private void revertIfFailed(Tweet t, String kind, boolean want, boolean ok, String err) {
        if (!ok) {
            applyLocal(t, kind, !want);
            notifyChanged(t);
            persist();
            Toast.makeText(this, getString(R.string.action_failed,
                    (err != null && err.contains("缺少接口编号")) ? getString(R.string.action_need_api) : err), Toast.LENGTH_SHORT).show();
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
        if (offlineMode) {
            persistOffline();
            return;
        }
        // 普通详情才写入 FeedStore；离线详情永不触碰主界面缓存。
        store.saveDetail(focalId, focal, new ArrayList<>(items.subList(1, items.size())), bottomCursor);
    }

    private void persistOffline() {
        if (items.isEmpty()) return;
        offlineStore.saveDetail(focalId, focal, new ArrayList<>(items.subList(1, items.size())), true);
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
        startActivity(i);
    }

    @Override
    public void onLink(Tweet t, String url) {
        if (url == null || url.isEmpty()) return;
        Intent i = new Intent(this, WebBrowserActivity.class);
        i.putExtra("url", url);
        startActivity(i);
    }

    @Override
    public void onTranslate(Tweet t) {
        if (offlineMode) {
            Toast.makeText(this, "离线缓存模式暂不支持翻译", Toast.LENGTH_SHORT).show();
            return;
        }
        translateTweet(t, true);
    }

    private void autoTranslateList(List<Tweet> list) {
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
        if (t == null || t.text == null || t.text.trim().isEmpty()) {
            if (userInit) Toast.makeText(this, "没有可翻译的文字", Toast.LENGTH_SHORT).show();
            return;
        }
        if (t.translation != null && !t.translation.isEmpty()) {
            t.showTranslation = true;
            notifyChanged(t);
            return;
        }
        if (t.translating && !userInit) return;
        if (userInit) Toast.makeText(this, t.translating ? "正在切换快速翻译…" : "正在翻译…", Toast.LENGTH_SHORT).show();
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
                if (userInit) Toast.makeText(this, "翻译失败：" + t.translationError, Toast.LENGTH_SHORT).show();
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
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 4) {
                if (t.translation != null && !t.translation.isEmpty()) {
                    t.showTranslation = !t.showTranslation;
                    notifyChanged(t);
                    persist();
                } else {
                    onTranslate(t);
                }
                return true;
            } else if (item.getItemId() == 1) {
                Intent ib = new Intent(TweetDetailActivity.this, WebBrowserActivity.class);
                ib.putExtra("url", t.statusUrl());
                startActivity(ib);
                return true;
            } else if (item.getItemId() == 2) {
                onShare(t);
                return true;
            } else if (item.getItemId() == 3) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.statusUrl()));
                Toast.makeText(this, "已复制链接", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        menu.show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (adapter != null && !offlineMode) adapter.resumeAutoplay();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (adapter != null) adapter.pauseAutoplay();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (adapter != null) adapter.pauseAutoplay();
        EngineBus.clearDetailListener(this);
    }
}