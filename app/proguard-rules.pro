# The WebView JavaScript interface methods are retained by their annotations.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
