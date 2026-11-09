# DirectVC ProGuard Rules

# Keep WebRTC native classes, interfaces, and JNI callbacks
-keep class org.webrtc.** { *; }
-keep interface org.webrtc.** { *; }

# Keep DirectVC media customizers, codec factories, and callbacks
-keep class com.directvc.media.** { *; }
-keep interface com.directvc.media.** { *; }

# Keep native methods
-keepclasseswithmembers class * {
    native <methods>;
}

# Keep crypto and security models
-keep class com.directvc.crypto.** { *; }
-keep class com.directvc.security.** { *; }
