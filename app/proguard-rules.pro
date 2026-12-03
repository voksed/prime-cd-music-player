# org.json and Media3 ship their own keep rules; nothing app-specific is reflected on.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# The BotGuard / solver WebViews call back into Kotlin through these.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
