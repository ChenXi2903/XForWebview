package com.xfw.webview.web;

import org.json.JSONObject;

import java.util.ArrayList;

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
    private static final ArrayList<DetailListener> detailListeners = new ArrayList<>();
    private static final ArrayList<HomeListener> homeListeners = new ArrayList<>();

    public static void setEngine(EngineController e) { engine = e; }
    public static EngineController getEngine() { return engine; }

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