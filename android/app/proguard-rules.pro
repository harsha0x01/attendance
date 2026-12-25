# Keep the JavascriptInterface bridge (methods are called from the web page)
-keepclassmembers class com.nrcm.attendance.MainActivity$NrcmBridge {
    @android.webkit.JavascriptInterface <methods>;
}
