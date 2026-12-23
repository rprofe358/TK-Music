# Sin renombrar: el motor en Rust llama a Kotlin por JNA y por JNI usando los nombres.
-dontobfuscate

# JNA y los enlaces de UniFFI se usan por reflexión desde código nativo.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.** { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**

# rustls-platform-verifier: Rust lo llama por JNI.
-keep class org.rustls.** { *; }

# La app entera (servicios, WebView con @JavascriptInterface, callbacks del motor).
-keep class org.sonora.mobile.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
