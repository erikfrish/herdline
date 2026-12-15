# Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: renamed to the Herdline package and identity.
# JNI entry points are looked up by name from libherdline.so.
-keep class io.github.erikfrish.herdline.core.Native { *; }
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
