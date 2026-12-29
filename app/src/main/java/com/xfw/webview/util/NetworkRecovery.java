package com.xfw.webview.util;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.net.HttpURLConnection;

/**
 * Network-loss recovery helper shared by file downloaders.
 *
 * <p>It registers a default-network callback, disconnects the active HttpURLConnection as soon as
 * the network is lost (so a blocked read() fails immediately instead of waiting for the socket
 * timeout), and lets callers wait in a wake-up-on-reconnect loop instead of using a long fixed
 * retry delay. Callers can then resume with HTTP Range against the partial file.
 */
public final class NetworkRecovery implements AutoCloseable {
    public interface StopCheck {
        boolean shouldStop();
    }

    private final ConnectivityManager cm;
    private final Object lock = new Object();
    private final ConnectivityManager.NetworkCallback callback;
    private volatile boolean online;
    private volatile boolean released;
    private volatile HttpURLConnection active;
    private boolean registered;

    public NetworkRecovery(Context context) {
        ConnectivityManager manager = null;
        if (context != null) {
            try {
                manager = (ConnectivityManager) context.getApplicationContext()
                        .getSystemService(Context.CONNECTIVITY_SERVICE);
            } catch (Throwable ignored) {}
        }
        cm = manager;
        online = computeOnline();
        callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                synchronized (lock) {
                    online = true;
                    lock.notifyAll();
                }
            }

            @Override
            public void onLost(Network network) {
                boolean now = computeOnline();
                HttpURLConnection conn = null;
                synchronized (lock) {
                    online = now;
                    if (!now) conn = active;
                    lock.notifyAll();
                }
                if (conn != null) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                boolean v = caps != null
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                synchronized (lock) {
                    if (v) online = true;
                    else online = computeOnline();
                    lock.notifyAll();
                }
            }

            @Override
            public void onUnavailable() {
                synchronized (lock) {
                    online = computeOnline();
                    lock.notifyAll();
                }
            }
        };
        if (cm != null) {
            try {
                cm.registerDefaultNetworkCallback(callback);
                registered = true;
            } catch (Throwable ignored) {}
        }
    }

    private boolean computeOnline() {
        try {
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean isOnline() {
        if (released) return computeOnline();
        boolean v = computeOnline();
        synchronized (lock) {
            online = v;
            if (v) lock.notifyAll();
        }
        return v;
    }

    /** Attach the currently active connection; if already offline, abort it right away. */
    public void attach(HttpURLConnection conn) {
        active = conn;
        if (conn != null && !isOnline()) {
            try { conn.disconnect(); } catch (Throwable ignored) {}
        }
    }

    public void detach(HttpURLConnection conn) {
        if (active == conn) active = null;
    }

    /**
     * Wait until the network is available again, waking on the system onAvailable callback.
     * timeoutMs <= 0 means wait until online, stop requested, or close().
     */
    public boolean awaitOnline(long timeoutMs, StopCheck stop) {
        long deadline = timeoutMs > 0 ? System.currentTimeMillis() + timeoutMs : Long.MAX_VALUE;
        while (true) {
            if (released) return false;
            if (stop != null && stop.shouldStop()) return false;
            synchronized (lock) {
                online = computeOnline();
                if (online) return true;
                long wait = 400L;
                if (deadline != Long.MAX_VALUE) {
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) return false;
                    wait = Math.min(wait, remaining);
                }
                try {
                    lock.wait(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    /**
     * Wait before a retry. Offline -> block until network returns (and return immediately);
     * online -> short capped backoff, still bailing out early if network drops or stop is set.
     */
    public boolean waitForRetry(long backoffMs, StopCheck stop) {
        if (released) return false;
        if (stop != null && stop.shouldStop()) return false;
        if (!isOnline()) return awaitOnline(0L, stop);
        long end = System.currentTimeMillis() + Math.max(0L, backoffMs);
        while (System.currentTimeMillis() < end) {
            if (released) return false;
            if (stop != null && stop.shouldStop()) return false;
            if (!isOnline()) return awaitOnline(0L, stop);
            long remain = end - System.currentTimeMillis();
            if (remain <= 0) break;
            try {
                Thread.sleep(Math.min(remain, 150L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !released && (stop == null || !stop.shouldStop());
    }

    @Override
    public void close() {
        released = true;
        HttpURLConnection conn = active;
        active = null;
        if (conn != null) {
            try { conn.disconnect(); } catch (Throwable ignored) {}
        }
        synchronized (lock) {
            lock.notifyAll();
        }
        if (registered && cm != null) {
            try { cm.unregisterNetworkCallback(callback); } catch (Throwable ignored) {}
            registered = false;
        }
    }
}
