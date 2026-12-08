# The release build is not minified. If it is turned on later, the methods that
# the web page calls must be kept.
-keepclassmembers class com.tomorrowos.host.novastar.bridge.NativeBridge {
    @android.webkit.JavascriptInterface <methods>;
}
