package com.xfw.webview.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Small in-memory log ring buffer surfaced in Settings -> 诊断. */
public class LogBus {
    private static final int MAX = 600;
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();

    public static synchronized void add(String line) {
        if (line == null) return;
        long t = System.currentTimeMillis();
        String stamped = android.text.format.DateFormat.format("HH:mm:ss", t) + "  " + line;
        LINES.addLast(stamped);
        while (LINES.size() > MAX) LINES.removeFirst();
    }

    public static synchronized List<String> snapshot() {
        return new ArrayList<>(LINES);
    }

    public static synchronized void clear() {
        LINES.clear();
    }
}