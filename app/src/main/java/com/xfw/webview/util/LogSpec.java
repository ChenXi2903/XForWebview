package com.xfw.webview.util;

import android.util.Log;

/**
 * XFW 日志规范（XFW-LOG/2.0）。
 *
 * <p>每一行日志都是单行、可流式读取、可 grep 的规范格式：
 * <pre>时间(ISO-8601 含毫秒和时区) 级别 模块 [线程/会话] 事件: 详细内容</pre>
 * 例：{@code 2026-12-24T22:40:12.123+08:00 I CACHE [compute/S-ab12cd] CACHE_START: trigger=manual}
 *
 * <p>级别：D=调试，I=信息，W=警告，E=错误（可恢复/失败），F=致命（崩溃）。
 * 每个会话启动时写一条 {@code SESSION_START}，携带应用版本、versionCode、补丁号、日志规范和进程信息，
 * 行内会话号用于跨进程、跨线程关联。所有日志同步写到 Android 原生 logcat（tag = {@code XFW-模块}），
 * 并由 {@link LogEngine} 持续追加到私有滚动日志文件。
 */
public final class LogSpec {
    private LogSpec() {}

    public static final String SCHEMA = "XFW-LOG/2.0";
    /** 本轮代码补丁标识；只在用户明确要求升版本时才会改变应用版本号。 */
    public static final String PATCH_TAG = "20261224-r7";

    public static final int RING_MAX = 900;
    public static final int STREAM_MAX_BYTES = 512 * 1024;
    public static final int STREAM_ROTATE_FILES = 3;
    public static final int REPORT_TAIL_LINES = 1200;
    public static final int BOOT_TAIL_LINES = 240;
    public static final int MAX_DETAIL_CHARS = 6000;

    public enum Level {
        DEBUG("D", Log.DEBUG, 1),
        INFO("I", Log.INFO, 2),
        WARN("W", Log.WARN, 3),
        ERROR("E", Log.ERROR, 4),
        FATAL("F", Log.ASSERT, 5);

        public final String code;
        public final int logcatPriority;
        public final int rank;

        Level(String code, int logcatPriority, int rank) {
            this.code = code;
            this.logcatPriority = logcatPriority;
            this.rank = rank;
        }

        public static Level fromCode(String code) {
            if (code == null) return INFO;
            switch (code) {
                case "D": return DEBUG;
                case "I": return INFO;
                case "W": return WARN;
                case "E": return ERROR;
                case "F": return FATAL;
                default: return INFO;
            }
        }
    }

    /** 功能模块标注；日志行中显示为稳定的大写模块码，方便按模块筛选和快速定位。 */
    public enum Module {
        APP("APP", "应用生命周期/启动/崩溃"),
        HOME("HOME", "主页界面与时间线交互"),
        FEED("FEED", "时间线/搜索数据合并与去重"),
        WEBVIEW("WEBVIEW", "内置网页/登录/弹窗/WebView 容器"),
        ENGINE("ENGINE", "GraphQL 引擎与接口缓存"),
        NET("NET", "网络/代理/连通性探测"),
        CACHE("CACHE", "离线缓存任务/选帖/逐帖落盘"),
        CACHE_UI("CACHE-UI", "离线缓存界面/滚动记忆/清理"),
        IMAGE("IMAGE", "图片加载与离线图片校验"),
        MEDIA("MEDIA", "视频/GIF 播放、清晰度与兜底"),
        TRANS("TRANS", "翻译服务与超时重试"),
        STORE("STORE", "本地持久化/主页缓存/离线数据"),
        ACTION("ACTION", "离线点赞/收藏/评论同步队列"),
        DETAIL("DETAIL", "帖子详情页"),
        PROFILE("PROFILE", "个人主页"),
        UPDATE("UPDATE", "应用更新/下载/安装"),
        PERM("PERM", "权限与 WebView 权限回调"),
        SETTINGS("SETTINGS", "设置页与诊断导出"),
        SYS("SYS", "未分类兜底");

        public final String code;
        public final String description;

        Module(String code, String description) {
            this.code = code;
            this.description = description;
        }

        public String logcatTag() {
            return "XFW-" + code;
        }

        public static Module fromCode(String code) {
            if (code == null) return SYS;
            for (Module m : values()) {
                if (m.code.equals(code)) return m;
            }
            return SYS;
        }
    }
}
