package com.xfw.webview.web;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Static access point so secondary activities can ask the background engine for data. */
public class EngineBus {
    public interface DetailListener {
        void onDetailPayload(JSONObject payload);
    }

    /** Secondary listener used by the offline-download builder to observe raw HomeTimeline pages. */
    public interface HomeListener {
        void onHomePayload(JSONObject payload);
    }

    private static volatile EngineController engine;
    /** Keys (id + content fingerprint) currently present in the home feed; lets offline cache avoid them. */
    private static volatile Set<String> homePostKeys = Collections.emptySet();
    private static final ArrayList<DetailListener> detailListeners = new ArrayList<>();
    private static final ArrayList<HomeListener> homeListeners = new ArrayList<>();

    public static void setEngine(EngineController e) { engine = e; }
    public static EngineController getEngine() { return engine; }

    public static void setHomePostKeys(Collection<String> keys) {
        Set<String> copy = new HashSet<>();
        if (keys != null) copy.addAll(keys);
        homePostKeys = Collections.unmodifiableSet(copy);
    }

    public static Set<String> getHomePostKeys() { return homePostKeys; }

    public static synchronized void setDetailListener(DetailListener l) {
        if (l == null) return;
        detailListeners.remove(l);
        detailListeners.add(l);
    }

    public static synchronized void clearDetailListener(DetailListener l) {
        detailListeners.remove(l);
    }

    public static synchronized void setHomeListener(HomeListener l) {
        if (l == null) return;
        homeListeners.remove(l);
        homeListeners.add(l);
    }

    public static synchronized void clearHomeListener(HomeListener l) {
        homeListeners.remove(l);
    }

    public static void dispatchHome(JSONObject payload) {
        HomeListener[] ls;
        synchronized (EngineBus.class) {
            ls = homeListeners.toArray(new HomeListener[0]);
        }
        for (HomeListener l : ls) l.onHomePayload(payload);
    }

    public static void dispatchDetail(JSONObject payload) {
        DetailListener[] ls;
        synchronized (EngineBus.class) {
            ls = detailListeners.toArray(new DetailListener[0]);
        }
        for (DetailListener l : ls) l.onDetailPayload(payload);
    }
}