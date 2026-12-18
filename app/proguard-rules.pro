# XFW keeps JavaScript bridge classes untouched by obfuscation.
-keepclassmembers class com.xfw.webview.web.** {
    @android.webkit.JavascriptInterface <methods>;
}