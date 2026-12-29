package com.xfw.webview;


import com.xfw.webview.util.XfwToast;
import com.xfw.webview.util.ThemeManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.annotation.OptIn;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.net.OfflineNetworkMonitor;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.ui.ZoomImageView;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.OfflineVideoStore;
import com.xfw.webview.util.VideoQuality;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen media pager: zoomable images and a segment-buffered video player.
 *
 * Video uses Media3 ExoPlayer with a small time-based load window (start after ~1.2s buffered,
 * read ahead at most ~10s, resume refilling below ~4s). This keeps weak-network playback responsive
 * instead of letting the player try to pull the entire file first. Animated GIFs from X are mp4
 * streams; they are looped without seek/speed/quality chrome and fall back to the still cover if
 * the mp4 cannot be played.
 */
@OptIn(markerClass = UnstableApi.class)
@SuppressWarnings({"UnstableApiUsage", "deprecation"})
public class MediaViewerActivity extends AppCompatActivity {

    private static final float[] SPEEDS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
    private static final int DEFAULT_SPEED_INDEX = 2;

    // Time-based segment window: 4s min buffer, 10s max read-ahead, start at 1.2s.
    private static final int BUFFER_MIN_MS = 4000;
    private static final int BUFFER_MAX_MS = 10000;
    private static final int PLAYBACK_START_MS = 1200;
    private static final int PLAYBACK_REBUFFER_MS = 2000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Tweet.Media> media = new ArrayList<>();
    private Tweet tweet;
    private int current = 0;

    private FrameLayout mediaRoot;
    private ZoomImageView zoomImage;
    private PlayerView playerView;
    private View tapLayer;
    private ProgressBar mediaLoading;
    private ProgressBar bufferingSpinner;
    private TextView tvSpeedBadge;
    private View topBar, imageNav, videoControls;
    private TextView tvCounter, tvCur, tvDur, btnSpeed, btnQuality, btnPrev, btnNext;
    private ImageView btnClose, btnPlay;
    private SeekBar seekBar;

    private ExoPlayer exo;
    private boolean gifPlaying = false;
    private List<Tweet.Media.Variant> variants = new ArrayList<>();
    private int variantIndex = 0;
    private boolean autoQuality = true;
    private boolean localFallbackTried = false;
    private boolean offlineMode = false;
    private boolean netMonitorAcquired = false;
    private int speedIndex = DEFAULT_SPEED_INDEX;
    private float currentSpeed = 1.0f;
    private int pendingSeek = 0;
    private boolean pendingPlay = false;
    private boolean draggingSeek = false;
    private boolean seekLoading = false;
    private boolean seekPlayWhenReady = false;
    private int seekTargetMs = 0;
    private boolean resumeOnResume = false;
    private int loadSeq = 0;
    private Tweet.Media currentMedia;

    // Buffering spinner state: white small spinner immediately, center blue spinner after 3s.
    private static final long BUFFERING_BLUE_DELAY_MS = 3000;
    private boolean prepared = false;
    private boolean buffering = false;
    private Runnable bufferingDelayRunnable;
    private Runnable longPressRunnable;
    private boolean videoLongPressActive = false;
    private boolean videoGestureMoved = false;
    private float videoDownX = 0f, videoDownY = 0f;
    private float videoDragDx = 0f;
    private boolean videoHorizontalSwipe = false;
    private float speedBeforeLongPress = 1f;
    private int touchSlop = 0;

    private final Runnable seekReadyCheck = new Runnable() {
        @Override public void run() { finishSeekIfReady(); }
    };

    private void finishSeekIfReady() {
        if (!seekLoading || exo == null) return;
        int state;
        try { state = exo.getPlaybackState(); } catch (Throwable t) { state = Player.STATE_IDLE; }
        if (state == Player.STATE_BUFFERING) {
            main.removeCallbacks(seekReadyCheck);
            main.postDelayed(seekReadyCheck, 120);
            return;
        }
        if (state != Player.STATE_READY && state != Player.STATE_ENDED) {
            main.removeCallbacks(seekReadyCheck);
            main.postDelayed(seekReadyCheck, 120);
            return;
        }
        // ExoPlayer 在 seek 刚下发的极短时间内可能仍报告旧的 READY；等播放位置真正落到目标附近再恢复
        if (state == Player.STATE_READY && seekTargetMs > 500) {
            long curPos = -1;
            try { curPos = exo.getCurrentPosition(); } catch (Throwable ignored) {}
            if (curPos >= 0 && curPos < seekTargetMs - 2500 && curPos < seekTargetMs / 2) {
                main.removeCallbacks(seekReadyCheck);
                main.postDelayed(seekReadyCheck, 120);
                return;
            }
        }
        main.removeCallbacks(seekReadyCheck);
        seekLoading = false;
        boolean resume = seekPlayWhenReady && !gifPlaying;
        buffering = false;
        cancelBufferingCallbacks();
        bufferingSpinner.setVisibility(View.GONE);
        mediaLoading.setVisibility(View.GONE);
        long pos = 0;
        try {
            if (resume) {
                if (state == Player.STATE_ENDED) exo.seekTo(0);
                applySpeed();
                exo.play();
            } else {
                exo.pause();
            }
            pos = exo.getCurrentPosition();
        } catch (Throwable ignored) {}
        LogBus.add("seek ready target=" + seekTargetMs + "ms pos=" + pos
                + "ms resume=" + resume + " (pre-drag playing=" + seekPlayWhenReady + ")");
        updatePlayIcon();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (exo != null && playerView.getVisibility() == View.VISIBLE && prepared && !draggingSeek) {
                try {
                    if (!gifPlaying) {
                        long pos = exo.getCurrentPosition();
                        if (seekBar.getMax() > 0) {
                            seekBar.setProgress((int) Math.min(pos, seekBar.getMax()));
                        }
                        tvCur.setText(fmt((int) Math.max(0, pos)));
                    }
                } catch (Throwable ignored) {}
            }
            main.postDelayed(this, 500);
        }
    };

    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_BUFFERING) {
                if (!prepared) {
                    mediaLoading.setVisibility(View.VISIBLE);
                } else {
                    onBufferingStart();
                    if (exo != null) {
                        LogBus.add("video buffering: pos=" + exo.getCurrentPosition()
                                + "ms buffered=" + exo.getBufferedPosition() + "ms");
                    }
                }
            } else if (state == Player.STATE_READY) {
                prepared = true;
                buffering = false;
                cancelBufferingCallbacks();
                bufferingSpinner.setVisibility(View.GONE);
                mediaLoading.setVisibility(View.GONE);
                long rawDur = C.TIME_UNSET;
                try { rawDur = exo == null ? C.TIME_UNSET : exo.getDuration(); } catch (Throwable ignored) {}
                int dur = (rawDur > 0 && rawDur != C.TIME_UNSET)
                        ? (int) Math.min(rawDur, Integer.MAX_VALUE) : 0;
                if (!gifPlaying && dur > 0) {
                    seekBar.setMax(dur);
                    tvDur.setText(fmt(dur));
                }
                if (pendingSeek > 0 && exo != null) {
                    int seek = dur > 0 ? Math.min(pendingSeek, Math.max(0, dur - 150)) : pendingSeek;
                    try { exo.seekTo(seek); } catch (Throwable ignored) {}
                }
                pendingSeek = 0;
                try { if (exo != null) exo.setPlaybackSpeed(currentSpeed); } catch (Throwable ignored) {}
                if (exo != null) {
                    if (seekLoading) {
                        // 拖动进度条后的读取完成：由 finishSeekIfReady 按拖动前状态恢复播放/保持暂停
                        main.removeCallbacks(seekReadyCheck);
                        main.post(seekReadyCheck);
                    } else if (pendingPlay) {
                        // 仅首次起播/切换画质时按标记播放；普通重缓冲不主动 pause，保留原 playWhenReady
                        exo.play();
                    }
                    long buffered = 0;
                    try { buffered = exo.getBufferedPosition(); } catch (Throwable ignored) {}
                    LogBus.add("video ready (segment window " + BUFFER_MIN_MS + "-" + BUFFER_MAX_MS
                            + "ms): dur=" + dur + "ms buffered=" + buffered + "ms"
                            + (gifPlaying ? " (GIF loop)" : ""));
                }
                pendingPlay = false;
                updatePlayIcon();
            } else if (state == Player.STATE_ENDED) {
                updatePlayIcon();
                if (gifPlaying && exo != null) {
                    try { exo.seekTo(0); exo.play(); } catch (Throwable ignored) {}
                }
            }
        }

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            updatePlayIcon();
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            mediaLoading.setVisibility(View.GONE);
            bufferingSpinner.setVisibility(View.GONE);
            cancelBufferingCallbacks();
            seekLoading = false;
            main.removeCallbacks(seekReadyCheck);
            prepared = false;
            String codeTmp = "unknown";
            try { codeTmp = error.getErrorCodeName(); } catch (Throwable ignored) {}
            final String codeName = codeTmp;
            LogBus.add("video error: " + codeName + " " + error.getMessage()
                    + (gifPlaying ? " (GIF)" : ""));
            updatePlayIcon();
            final boolean wasGif = gifPlaying;
            final Tweet.Media failed = currentMedia;
            boolean localFailed = false;
            try {
                Tweet.Media.Variant cur = (variants != null && variantIndex >= 0 && variantIndex < variants.size())
                        ? variants.get(variantIndex) : null;
                localFailed = cur != null && cur.url != null && cur.url.startsWith("file://");
            } catch (Throwable ignored) {}
            if (localFailed && !localFallbackTried && tryOnlineFallbackFromLocal()) {
                return;
            }
            main.post(() -> {
                if (isFinishing()) return;
                if (wasGif && failed != null && failed == currentMedia) {
                    XfwToast.show(MediaViewerActivity.this, "GIF 播放失败，已显示封面");
                    showImage(failed);
                } else {
                    XfwToast.show(MediaViewerActivity.this, "视频播放失败（" + codeName + "）");
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        offlineMode = getIntent().getBooleanExtra("offline_mode", false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_media_viewer);

        mediaRoot = findViewById(R.id.mediaRoot);
        zoomImage = findViewById(R.id.zoomImage);
        playerView = findViewById(R.id.playerView);
        tapLayer = findViewById(R.id.tapLayer);
        mediaLoading = findViewById(R.id.mediaLoading);
        bufferingSpinner = findViewById(R.id.bufferingSpinner);
        tvSpeedBadge = findViewById(R.id.tvSpeedBadge);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        topBar = findViewById(R.id.topBar);
        imageNav = findViewById(R.id.imageNav);
        videoControls = findViewById(R.id.videoControls);
        tvCounter = findViewById(R.id.tvCounter);
        tvCur = findViewById(R.id.tvCur);
        tvDur = findViewById(R.id.tvDur);
        btnSpeed = findViewById(R.id.btnSpeed);
        btnQuality = findViewById(R.id.btnQuality);
        btnPrev = findViewById(R.id.btnPrev);
        btnNext = findViewById(R.id.btnNext);
        btnClose = findViewById(R.id.btnClose);
        btnPlay = findViewById(R.id.btnPlay);
        seekBar = findViewById(R.id.seekBar);

        try {
            String raw = getIntent().getStringExtra("tweet_json");
            if (raw != null) tweet = Tweet.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {}
        if (tweet == null || tweet.media == null || tweet.media.isEmpty()) {
            XfwToast.show(this, "没有可查看的媒体");
            finish();
            return;
        }
        media.addAll(tweet.media);
        current = getIntent().getIntExtra("index", 0);
        if (current < 0 || current >= media.size()) current = 0;

        btnClose.setOnClickListener(v -> finish());
        btnPrev.setOnClickListener(v -> showAt(current - 1));
        btnNext.setOnClickListener(v -> showAt(current + 1));

        bufferingDelayRunnable = () -> {
            if (buffering && playerView.getVisibility() == View.VISIBLE && !isFinishing()) {
                // Reuse the existing center blue spinner once buffering exceeds 3 seconds.
                bufferingSpinner.setVisibility(View.GONE);
                mediaLoading.setVisibility(View.VISIBLE);
            }
        };
        longPressRunnable = () -> {
            if (playerView.getVisibility() != View.VISIBLE || exo == null || seekLoading) return;
            boolean playing = false;
            try { playing = exo.isPlaying(); } catch (Throwable ignored) {}
            if (!playing) return;
            videoLongPressActive = true;
            speedBeforeLongPress = currentSpeed;
            currentSpeed = 2.0f;
            applySpeed();
            tvSpeedBadge.setVisibility(View.VISIBLE);
            LogBus.add("video long-press 2x start");
        };
        tapLayer.setOnTouchListener(this::onVideoSurfaceTouch);

        zoomImage.setTapListener(new ZoomImageView.TapListener() {
            @Override
            public void onSingleTap() {
                boolean show = topBar.getVisibility() != View.VISIBLE;
                topBar.setVisibility(show ? View.VISIBLE : View.GONE);
                if (media.size() > 1) imageNav.setVisibility(show ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onDismissDrag(float dy) {
                float f = Math.min(1f, Math.abs(dy) / Math.max(1f, mediaRoot.getHeight() * 0.35f));
                applyDismissVisual(f);
            }

            @Override
            public void onDismissRelease(float dy) {
                finish();
            }

            @Override
            public void onDismissCancel() {
                applyDismissVisual(0f);
            }

            @Override
            public void onHorizontalSwipe(int direction) {
                if (media.size() > 1) showAt(current + direction);
            }
        });

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) tvCur.setText(fmt(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                if (videoLongPressActive) endLongPress();
                draggingSeek = true;
                main.removeCallbacks(seekReadyCheck);
                if (!seekLoading && exo != null) {
                    try { seekPlayWhenReady = exo.getPlayWhenReady() || exo.isPlaying(); }
                    catch (Throwable ignored) { seekPlayWhenReady = false; }
                }
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                draggingSeek = false;
                if (exo == null) return;
                int target = bar.getProgress();
                seekTargetMs = target;
                seekLoading = true;
                buffering = false;
                cancelBufferingCallbacks();
                bufferingSpinner.setVisibility(View.GONE);
                if (prepared) onBufferingStart(); else mediaLoading.setVisibility(View.VISIBLE);
                try {
                    exo.seekTo(target);
                    // 拖完后先暂停等待目标位置加载完成；中间对播放键的点击会被忽略
                    exo.setPlayWhenReady(false);
                } catch (Throwable ignored) {}
                LogBus.add("seek start target=" + target + "ms resumeAfterLoad="
                        + (seekPlayWhenReady && !gifPlaying) + " (pre-drag playing=" + seekPlayWhenReady + ")");
                updatePlayIcon();
                main.removeCallbacks(seekReadyCheck);
                main.postDelayed(seekReadyCheck, 80);
            }
        });

        btnPlay.setOnClickListener(v -> {
            if (exo == null) return;
            if (seekLoading) {
                LogBus.add("seek loading: ignore play/pause tap");
                return;
            }
            try {
                if (exo.isPlaying()) {
                    exo.pause();
                } else {
                    if (exo.getPlaybackState() == Player.STATE_ENDED) exo.seekTo(0);
                    applySpeed();
                    exo.play();
                }
            } catch (Throwable ignored) {}
            updatePlayIcon();
            main.removeCallbacks(tick);
            main.post(tick);
        });

        btnSpeed.setOnClickListener(v -> {
            speedIndex = (speedIndex + 1) % SPEEDS.length;
            currentSpeed = SPEEDS[speedIndex];
            btnSpeed.setText(SPEED_LABELS[speedIndex]);
            applySpeed();
        });

        btnQuality.setOnClickListener(v -> showQualityDialog());

        showAt(current);
    }

    private void ensureExo() {
        if (exo != null) return;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Prefs.defaultUa(this))
                .setConnectTimeoutMs(8000)
                .setReadTimeoutMs(12000)
                .setAllowCrossProtocolRedirects(true);
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(BUFFER_MIN_MS, BUFFER_MAX_MS, PLAYBACK_START_MS, PLAYBACK_REBUFFER_MS)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        exo = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http)))
                .setLoadControl(load)
                .build();
        playerView.setPlayer(exo);
        exo.addListener(playerListener);
    }

    private static boolean isGifMedia(Tweet.Media m) {
        if (m == null || m.type == null) return false;
        return "gif".equalsIgnoreCase(m.type) || "animated_gif".equalsIgnoreCase(m.type);
    }

    private List<Tweet.Media.Variant> resolveVariants(Tweet.Media m) {
        List<Tweet.Media.Variant> out = new ArrayList<>();
        if (m == null) return out;
        Tweet.Media.Variant local = null;
        if (m.variants != null) {
            for (Tweet.Media.Variant v : m.variants) {
                if (v != null && v.url != null && !v.url.isEmpty()) {
                    VideoQuality.fillDims(v);
                    out.add(v);
                }
            }
        }
        if (out.isEmpty() && m.videoUrl != null && !m.videoUrl.isEmpty()) {
            Tweet.Media.Variant v = new Tweet.Media.Variant();
            v.url = m.videoUrl;
            v.label = isGifMedia(m) ? "GIF" : "默认";
            VideoQuality.fillDims(v);
            out.add(v);
        }
        // Prefer an offline-cached full video file over remote variants so playback works without network.
        // Check the auto-selected quality first, then fall back to any other cached variant.
        int autoPref = VideoQuality.chooseIndex(this, out);
        java.util.List<Integer> cacheOrder = new ArrayList<>();
        if (autoPref >= 0 && autoPref < out.size()) cacheOrder.add(autoPref);
        for (int i = 0; i < out.size(); i++) {
            if (i != autoPref) cacheOrder.add(i);
        }
        for (int ci : cacheOrder) {
            Tweet.Media.Variant v = out.get(ci);
            if (v != null && OfflineVideoStore.hasCached(this, v.url)) {
                local = new Tweet.Media.Variant();
                local.url = Uri.fromFile(OfflineVideoStore.fileForUrl(this, v.url)).toString();
                local.label = (v.label == null || v.label.isEmpty() ? "默认" : v.label) + "（离线）";
                local.bitrate = v.bitrate;
                local.width = v.width;
                local.height = v.height;
                break;
            }
        }
        if (local == null && m.videoUrl != null && !m.videoUrl.isEmpty()
                && OfflineVideoStore.hasCached(this, m.videoUrl)) {
            local = new Tweet.Media.Variant();
            local.url = Uri.fromFile(OfflineVideoStore.fileForUrl(this, m.videoUrl)).toString();
            local.label = (isGifMedia(m) ? "GIF" : "默认") + "（离线）";
            Tweet.Media.Variant remote = new Tweet.Media.Variant();
            remote.url = m.videoUrl;
            VideoQuality.fillDims(remote);
            local.width = remote.width;
            local.height = remote.height;
        }
        if (local != null) {
            final String localUrl = local.url;
            out.removeIf(v -> localUrl.equals(v.url));
            out.add(0, local);
        }
        return out;
    }

    /** Auto mode prefers an offline-cached local file; otherwise picks the variant matching this device. */
    private int computeAutoIndex() {
        if (variants == null || variants.isEmpty()) return 0;
        String firstUrl = variants.get(0).url;
        if (firstUrl != null && firstUrl.startsWith("file://")) return 0;
        int idx = VideoQuality.chooseIndex(this, variants);
        return idx >= 0 && idx < variants.size() ? idx : 0;
    }

    private void updateQualityButton() {
        if (btnQuality == null || variants == null || variants.isEmpty()) return;
        if (variantIndex < 0 || variantIndex >= variants.size()) variantIndex = 0;
        String label = VideoQuality.labelFor(variants.get(variantIndex));
        btnQuality.setText((autoQuality ? "自动 · " : "") + label);
    }

    private void showAt(int index) {
        if (media.isEmpty()) return;
        int n = media.size();
        current = ((index % n) + n) % n;
        Tweet.Media m = media.get(current);
        currentMedia = m;
        tvCounter.setText(n > 1 ? (current + 1) + " / " + n : "");
        if ("video".equalsIgnoreCase(m.type) || isGifMedia(m)) {
            if (resolveVariants(m).isEmpty()) {
                XfwToast.show(this, isGifMedia(m) ? "GIF 地址缺失，已显示封面" : "该媒体没有可播放的视频地址");
                showImage(m);
            } else {
                showVideo(m);
            }
        } else {
            showImage(m);
        }
    }

    private void showImage(Tweet.Media m) {
        stopVideo();
        playerView.setVisibility(View.GONE);
        videoControls.setVisibility(View.GONE);
        tapLayer.setVisibility(View.GONE);
        bufferingSpinner.setVisibility(View.GONE);
        tvSpeedBadge.setVisibility(View.GONE);
        applyDismissVisual(0f);
        topBar.setVisibility(View.VISIBLE);
        playerView.setTranslationX(0f);
        zoomImage.setAlpha(1f);
        zoomImage.setVisibility(View.VISIBLE);
        boolean multiple = media.size() > 1;
        imageNav.setVisibility(multiple ? View.VISIBLE : View.GONE);
        positionImageNav(false);
        btnPrev.setAlpha(current > 0 ? 1f : 0.35f);
        btnNext.setAlpha(current < media.size() - 1 ? 1f : 0.35f);

        final int seq = ++loadSeq;
        mediaLoading.setVisibility(View.VISIBLE);
        zoomImage.resetZoom();
        String src = m.url != null && !m.url.isEmpty() ? m.url : m.thumb;
        ImageLoader loader = ImageLoader.get(this);
        // Offline cache archives the exact media URL key (usually m.url/m.thumb without ?name=).
        // Rewriting it to ?name=orig changes the disk-cache hash, which made offline images spin
        // forever. Pick any candidate that is already cached locally, otherwise use origUrl.
        String displayUrl = null;
        String[] candidates = new String[]{m.url, m.thumb, src, origUrl(src)};
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isEmpty() && loader.hasCachedOrOffline(candidate)) {
                displayUrl = candidate;
                break;
            }
        }
        if (displayUrl == null) displayUrl = origUrl(src);
        loader.load(displayUrl, zoomImage, false, () -> {
            if (seq == loadSeq) mediaLoading.setVisibility(View.GONE);
        });
    }

    private void showVideo(Tweet.Media m) {
        loadSeq++;
        final boolean gif = isGifMedia(m);
        gifPlaying = gif;
        zoomImage.setVisibility(View.GONE);
        boolean multiple = media.size() > 1;
        imageNav.setVisibility(multiple ? View.VISIBLE : View.GONE);
        btnPrev.setAlpha(current > 0 ? 1f : 0.35f);
        btnNext.setAlpha(current < media.size() - 1 ? 1f : 0.35f);
        topBar.setVisibility(View.VISIBLE);
        topBar.setAlpha(1f);
        playerView.setTranslationX(0f);
        playerView.setVisibility(View.VISIBLE);
        tapLayer.setVisibility(View.VISIBLE);
        videoControls.setVisibility(View.VISIBLE);
        positionImageNav(true);
        prepared = false;
        buffering = false;
        seekLoading = false;
        main.removeCallbacks(seekReadyCheck);
        videoLongPressActive = false;
        cancelBufferingCallbacks();
        bufferingSpinner.setVisibility(View.GONE);
        mediaLoading.setVisibility(View.VISIBLE);
        tvSpeedBadge.setVisibility(View.GONE);

        variants = resolveVariants(m);
        localFallbackTried = false;
        if (variants.isEmpty()) {
            mediaLoading.setVisibility(View.GONE);
            XfwToast.show(this, "该媒体没有可播放的视频地址");
            return;
        }
        autoQuality = true;
        variantIndex = computeAutoIndex();
        Tweet.Media.Variant selected = variants.get(variantIndex);
        speedIndex = DEFAULT_SPEED_INDEX;
        currentSpeed = SPEEDS[speedIndex];
        btnSpeed.setText(SPEED_LABELS[speedIndex]);
        // GIFs are silent looping mp4s: hide video-only chrome.
        int vis = gif ? View.GONE : View.VISIBLE;
        seekBar.setVisibility(vis);
        tvCur.setVisibility(vis);
        tvDur.setVisibility(vis);
        btnSpeed.setVisibility(vis);
        btnQuality.setVisibility((!gif && variants.size() > 1) ? View.VISIBLE : View.GONE);
        updateQualityButton();
        pendingSeek = 0;
        pendingPlay = true;
        prepared = false;
        tvCur.setText("0:00");
        tvDur.setText("0:00");
        seekBar.setMax(0);
        seekBar.setProgress(0);
        updatePlayIcon();
        LogBus.add("video auto quality: " + VideoQuality.deviceDescription(this)
                + " picked=" + VideoQuality.labelFor(selected) + " idx=" + variantIndex + "/" + variants.size());

        ensureExo();
        try {
            exo.stop();
            exo.clearMediaItems();
            exo.setRepeatMode(gif ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
            exo.setPlaybackSpeed(currentSpeed);
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(selected.url)));
            exo.prepare();
            exo.setPlayWhenReady(true);
            LogBus.add("video load: " + m.type + " url=" + shortenUrl(selected.url)
                    + " bufferWindow=" + BUFFER_MIN_MS + "-" + BUFFER_MAX_MS + "ms");
        } catch (Throwable t) {
            mediaLoading.setVisibility(View.GONE);
            LogBus.add("video set uri error: " + t);
            XfwToast.show(this, "视频地址无效");
        }
        main.removeCallbacks(tick);
        main.post(tick);
    }

    /**
     * If a locally archived video fails to decode/play, transparently switch to the best online
     * variant (if any network is available). Returns true when a fallback attempt was started.
     */
    private boolean tryOnlineFallbackFromLocal() {
        if (variants == null || variants.isEmpty()) return false;
        boolean online = offlineMode ? OfflineNetworkMonitor.hasConnectivity(this)
                : OfflineActionQueue.isOnline(this);
        if (!online) {
            LogBus.add("offline video fallback skipped: no network");
            return false;
        }
        List<Tweet.Media.Variant> remote = new ArrayList<>();
        List<Integer> remoteIdx = new ArrayList<>();
        for (int i = 0; i < variants.size(); i++) {
            Tweet.Media.Variant v = variants.get(i);
            if (v != null && v.url != null && !v.url.isEmpty() && !v.url.startsWith("file://")) {
                remote.add(v);
                remoteIdx.add(i);
            }
        }
        if (remote.isEmpty()) {
            LogBus.add("offline video fallback skipped: no remote variant");
            return false;
        }
        int pick = VideoQuality.chooseIndex(this, remote);
        if (pick < 0 || pick >= remoteIdx.size()) pick = 0;
        int remoteIndex = remoteIdx.get(pick);
        int pos = 0;
        try { if (exo != null) pos = (int) Math.max(0, exo.getCurrentPosition()); } catch (Throwable ignored) {}
        localFallbackTried = true;
        variantIndex = remoteIndex;
        Tweet.Media.Variant v = variants.get(variantIndex);
        updateQualityButton();
        pendingSeek = pos;
        pendingPlay = true;
        prepared = false;
        buffering = false;
        seekLoading = false;
        main.removeCallbacks(seekReadyCheck);
        cancelBufferingCallbacks();
        bufferingSpinner.setVisibility(View.GONE);
        mediaLoading.setVisibility(View.VISIBLE);
        tvSpeedBadge.setVisibility(View.GONE);
        LogBus.add("offline video failed, fallback online: " + VideoQuality.labelFor(v)
                + " pos=" + pos + " idx=" + variantIndex + "/" + variants.size());
        XfwToast.show(this, "离线视频不可用，已切换在线播放");
        try {
            ensureExo();
            if (exo != null) {
                exo.stop();
                exo.clearMediaItems();
                exo.setRepeatMode(gifPlaying ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
                exo.setPlaybackSpeed(currentSpeed);
                exo.setMediaItem(MediaItem.fromUri(Uri.parse(v.url)));
                exo.prepare();
                exo.setPlayWhenReady(true);
            }
        } catch (Throwable t) {
            LogBus.add("offline video fallback prepare error: " + t);
            return false;
        }
        return true;
    }

    private void showQualityDialog() {
        if (variants.size() <= 1) return;
        final int autoIdx = computeAutoIndex();
        String[] labels = new String[variants.size() + 1];
        labels[0] = "自动（" + VideoQuality.labelFor(variants.get(autoIdx))
                + " · " + VideoQuality.deviceBand(this).name + "）";
        for (int i = 0; i < variants.size(); i++) {
            Tweet.Media.Variant v = variants.get(i);
            String lb = VideoQuality.labelFor(v);
            if (v.bitrate > 0 && !lb.contains("k")) {
                lb += "（" + Math.round(v.bitrate / 1000) + " kbps）";
            }
            labels[i + 1] = lb;
        }
        int checked = autoQuality ? 0 : variantIndex + 1;
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle("选择画质")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    if (which == 0) {
                        applyVariant(autoIdx, true);
                    } else {
                        applyVariant(which - 1, false);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void applyVariant(int which, boolean auto) {
        if (which < 0 || which >= variants.size()) return;
        boolean modeChanged = autoQuality != auto;
        autoQuality = auto;
        if (which == variantIndex) {
            updateQualityButton();
            if (modeChanged) {
                LogBus.add("video quality mode: " + (auto ? "auto" : "manual")
                        + " " + VideoQuality.labelFor(variants.get(which)));
            }
            return;
        }
        switchVariant(which);
    }

    private void switchVariant(int which) {
        if (which < 0 || which >= variants.size() || which == variantIndex) return;
        int pos = 0;
        boolean wasPlaying = false;
        try {
            if (exo != null) {
                pos = (int) Math.max(0, exo.getCurrentPosition());
                wasPlaying = exo.getPlayWhenReady() || exo.isPlaying();
            }
        } catch (Throwable ignored) {}
        variantIndex = which;
        Tweet.Media.Variant v = variants.get(which);
        if (v != null && v.url != null && v.url.startsWith("file://")) localFallbackTried = false;
        updateQualityButton();
        pendingSeek = pos;
        pendingPlay = wasPlaying;
        prepared = false;
        buffering = false;
        seekLoading = false;
        main.removeCallbacks(seekReadyCheck);
        cancelBufferingCallbacks();
        bufferingSpinner.setVisibility(View.GONE);
        tvSpeedBadge.setVisibility(View.GONE);
        mediaLoading.setVisibility(View.VISIBLE);
        LogBus.add("video switch quality: " + (autoQuality ? "auto " : "manual ")
                + VideoQuality.labelFor(v));
        ensureExo();
        try {
            exo.stop();
            exo.clearMediaItems();
            exo.setRepeatMode(Player.REPEAT_MODE_OFF);
            exo.setPlaybackSpeed(currentSpeed);
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(v.url)));
            exo.prepare();
            exo.setPlayWhenReady(wasPlaying);
        } catch (Throwable ignored) {}
    }

    private void stopVideo() {
        main.removeCallbacks(tick);
        loadSeq++;
        prepared = false;
        buffering = false;
        seekLoading = false;
        main.removeCallbacks(seekReadyCheck);
        gifPlaying = false;
        videoLongPressActive = false;
        pendingSeek = 0;
        pendingPlay = false;
        cancelBufferingCallbacks();
        if (bufferingSpinner != null) bufferingSpinner.setVisibility(View.GONE);
        if (tvSpeedBadge != null) tvSpeedBadge.setVisibility(View.GONE);
        if (exo != null) {
            try {
                exo.stop();
                exo.clearMediaItems();
            } catch (Throwable ignored) {}
        }
    }

    private void cancelBufferingCallbacks() {
        if (bufferingDelayRunnable != null) main.removeCallbacks(bufferingDelayRunnable);
        if (longPressRunnable != null) main.removeCallbacks(longPressRunnable);
    }

    private void onBufferingStart() {
        if (currentMedia == null) return;
        if (!("video".equalsIgnoreCase(currentMedia.type) || isGifMedia(currentMedia))) return;
        if (playerView.getVisibility() != View.VISIBLE) return;
        buffering = true;
        if (bufferingDelayRunnable != null) main.removeCallbacks(bufferingDelayRunnable);
        if (prepared) {
            mediaLoading.setVisibility(View.GONE);
            bufferingSpinner.setVisibility(View.VISIBLE);
        }
        if (bufferingDelayRunnable != null) {
            main.postDelayed(bufferingDelayRunnable, BUFFERING_BLUE_DELAY_MS);
        }
    }

    private void onBufferingEnd() {
        buffering = false;
        if (bufferingDelayRunnable != null) main.removeCallbacks(bufferingDelayRunnable);
        bufferingSpinner.setVisibility(View.GONE);
        if (prepared && playerView.getVisibility() == View.VISIBLE) {
            mediaLoading.setVisibility(View.GONE);
        }
    }

    private boolean onVideoSurfaceTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                videoDownX = e.getX();
                videoDownY = e.getY();
                videoDragDx = 0f;
                videoHorizontalSwipe = false;
                videoGestureMoved = false;
                videoLongPressActive = false;
                playerView.setTranslationX(0f);
                if (longPressRunnable != null) {
                    main.removeCallbacks(longPressRunnable);
                    main.postDelayed(longPressRunnable, 300);
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!videoGestureMoved) {
                    float dx = e.getX() - videoDownX;
                    float dy = e.getY() - videoDownY;
                    if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                        videoGestureMoved = true;
                        if (!videoLongPressActive && longPressRunnable != null) {
                            main.removeCallbacks(longPressRunnable);
                        }
                        // 多图/多视频/混合媒体：视频页同样支持左右滑动切换
                        if (!videoLongPressActive && media.size() > 1
                                && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                            videoHorizontalSwipe = true;
                        }
                    }
                }
                if (videoHorizontalSwipe) {
                    videoDragDx = e.getX() - videoDownX;
                    float max = Math.max(1f, v.getWidth() * 0.22f);
                    float shift = Math.max(-max, Math.min(max, videoDragDx * 0.25f));
                    playerView.setTranslationX(shift);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (longPressRunnable != null) main.removeCallbacks(longPressRunnable);
                if (videoLongPressActive) {
                    endLongPress();
                } else if (videoHorizontalSwipe) {
                    float threshold = Math.max(touchSlop * 3f, v.getWidth() * 0.14f);
                    if (Math.abs(videoDragDx) > threshold) {
                        showAt(current + (videoDragDx < 0 ? 1 : -1));
                    } else {
                        playerView.setTranslationX(0f);
                    }
                } else if (!videoGestureMoved) {
                    toggleVideoControls();
                }
                videoHorizontalSwipe = false;
                videoDragDx = 0f;
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (longPressRunnable != null) main.removeCallbacks(longPressRunnable);
                if (videoLongPressActive) endLongPress();
                videoHorizontalSwipe = false;
                videoDragDx = 0f;
                playerView.setTranslationX(0f);
                return true;
        }
        return true;
    }

    private void positionImageNav(boolean video) {
        float d = getResources().getDisplayMetrics().density;
        boolean controlsShown = video && videoControls.getVisibility() == View.VISIBLE;
        imageNav.setTranslationY(controlsShown ? -72f * d : 0f);
    }

    private void endLongPress() {
        if (!videoLongPressActive) return;
        videoLongPressActive = false;
        currentSpeed = speedBeforeLongPress;
        applySpeed();
        tvSpeedBadge.setVisibility(View.GONE);
        LogBus.add("video long-press 2x end");
    }

    private void applyDismissVisual(float fraction) {
        float f = Math.max(0f, Math.min(1f, fraction));
        try {
            if (mediaRoot.getBackground() != null) mediaRoot.getBackground().mutate().setAlpha((int) (255 * (1f - f * 0.8f)));
        } catch (Throwable ignored) {}
        float a = 1f - f * 0.85f;
        topBar.setAlpha(a);
        imageNav.setAlpha(a);
        zoomImage.setAlpha(1f - f * 0.35f);
    }

    private void applySpeed() {
        if (exo == null) return;
        try {
            exo.setPlaybackSpeed(currentSpeed);
        } catch (Throwable t) {
            LogBus.add("video speed error: " + t);
        }
    }

    private void toggleVideoControls() {
        videoControls.setVisibility(videoControls.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        positionImageNav("video".equalsIgnoreCase(currentMedia == null ? "" : currentMedia.type)
                || isGifMedia(currentMedia));
    }

    private void updatePlayIcon() {
        boolean playing = false;
        if (!seekLoading) {
            try { playing = exo != null && exo.isPlaying(); } catch (Throwable ignored) {}
        }
        btnPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
    }

    private static String shortenUrl(String u) {
        if (u == null) return "";
        int q = u.indexOf('?');
        String base = q > 0 ? u.substring(0, q) : u;
        return base.length() > 96 ? "…" + base.substring(base.length() - 96) : base;
    }

    private static String origUrl(String u) {
        if (u == null || u.isEmpty()) return u;
        if (u.startsWith("file:") || u.startsWith("content:") || u.startsWith("data:")) return u;
        if (u.contains("name=")) return u.replaceAll("name=[a-zA-Z0-9_]+", "name=orig");
        return u + (u.contains("?") ? "&name=orig" : "?name=orig");
    }

    private static String fmt(int ms) {
        if (ms < 0) ms = 0;
        int totalSec = ms / 1000;
        int h = totalSec / 3600;
        int m = (totalSec % 3600) / 60;
        int s = totalSec % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(java.util.Locale.US, "%d:%02d", m, s);
    }

    private void hideSystemBars() {
        try {
            getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
            // keep top/bottom overlays above whatever X-style layout we load
            topBar.bringToFront();
            videoControls.bringToFront();
            imageNav.bringToFront();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (offlineMode && !netMonitorAcquired) {
            netMonitorAcquired = true;
            OfflineNetworkMonitor.acquire(this);
        }
        hideSystemBars();
        main.removeCallbacks(tick);
        main.post(tick);
        if (resumeOnResume && exo != null && playerView.getVisibility() == View.VISIBLE) {
            resumeOnResume = false;
            applySpeed();
            try { exo.play(); } catch (Throwable ignored) {}
            updatePlayIcon();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (offlineMode && netMonitorAcquired) {
            netMonitorAcquired = false;
            OfflineNetworkMonitor.release();
        }
        main.removeCallbacks(tick);
        main.removeCallbacks(seekReadyCheck);
        if (seekLoading) {
            // 退到后台时暂停拖动后的自动续播，回前台按拖动前状态恢复
            seekLoading = false;
            resumeOnResume = seekPlayWhenReady && !gifPlaying;
            mediaLoading.setVisibility(View.GONE);
            cancelBufferingCallbacks();
        }
        if (videoLongPressActive) endLongPress();
        if (longPressRunnable != null) main.removeCallbacks(longPressRunnable);
        if (bufferingDelayRunnable != null) main.removeCallbacks(bufferingDelayRunnable);
        buffering = false;
        if (bufferingSpinner != null) bufferingSpinner.setVisibility(View.GONE);
        if (tvSpeedBadge != null) tvSpeedBadge.setVisibility(View.GONE);
        try {
            if (playerView.getVisibility() == View.VISIBLE && exo != null && exo.isPlaying()) {
                resumeOnResume = true;
                exo.pause();
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (offlineMode && netMonitorAcquired) {
            netMonitorAcquired = false;
            OfflineNetworkMonitor.release();
        }
        main.removeCallbacks(tick);
        main.removeCallbacks(seekReadyCheck);
        cancelBufferingCallbacks();
        if (exo != null) {
            try {
                exo.removeListener(playerListener);
                exo.release();
            } catch (Throwable ignored) {}
            exo = null;
        }
        try { playerView.setPlayer(null); } catch (Throwable ignored) {}
    }
}
