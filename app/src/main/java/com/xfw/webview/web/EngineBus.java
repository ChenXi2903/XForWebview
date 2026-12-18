package com.xfw.webview.web;

import org.json.JSONObject;

import java.util.ArrayList;

/** Static access point so secondary activities can ask the background engine for data. */
public class EngineBus {
    public interface DetailListener {
        void onDetailPayload(JSONObject payload);
    }

    private static volatile EngineController engine;
    private static final ArrayList<DetailListener> detailListeners = new ArrayList<>();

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

    public static void dispatchDetail(JSONObject payload) {
        DetailListener l;
        synchronized (EngineBus.class) {
            l = detailListeners.isEmpty() ? null : detailListeners.get(detailListeners.size() - 1);
        }
        if (l != null) l.onDetailPayload(payload);
    }
}