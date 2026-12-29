package com.xfw.webview.util;

import android.content.Context;

import java.util.List;

/**
 * 日志门面：保留旧的 {@link #add(String)} 调用方式，同时提供按模块/事件输出的规范 API。
 * 真正的流式输出、滚动文件、logcat、崩溃捕获和诊断报告由 {@link LogEngine} 负责。
 */
public class LogBus {
    private LogBus() {}

    /** 旧的纯文本日志入口：自动推断模块、级别和事件名后进入统一流式日志管线。 */
    public static void add(String line) {
        LogEngine.legacy(line);
    }

    public static void add(LogSpec.Module module, String event, String detail) {
        LogEngine.log(LogSpec.Level.INFO, module, event, detail);
    }

    public static void d(LogSpec.Module module, String event, String detail) {
        LogEngine.log(LogSpec.Level.DEBUG, module, event, detail);
    }

    public static void i(LogSpec.Module module, String event, String detail) {
        LogEngine.log(LogSpec.Level.INFO, module, event, detail);
    }

    public static void w(LogSpec.Module module, String event, String detail) {
        LogEngine.log(LogSpec.Level.WARN, module, event, detail);
    }

    public static void e(LogSpec.Module module, String event, String detail) {
        LogEngine.log(LogSpec.Level.ERROR, module, event, detail);
    }

    public static void fatal(LogSpec.Module module, String event, String detail) {
        LogEngine.log(LogSpec.Level.FATAL, module, event, detail);
    }

    public static List<String> snapshot() {
        return LogEngine.snapshot();
    }

    public static String diagnosisSummary() {
        return LogEngine.diagnosisSummary();
    }

    public static void clear() {
        LogEngine.clear();
    }

    public static void flush() {
        LogEngine.flush();
    }

    /** 生成带版本信息、快速定位、模块说明和流式日志尾部的完整诊断报告。 */
    public static String buildReport(Context context, String configSnapshot) {
        return LogEngine.buildReport(context, configSnapshot);
    }
}
