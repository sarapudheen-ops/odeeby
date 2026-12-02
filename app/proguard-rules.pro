# Odeeby is offline-first. Keep the protocol model and simulator out of
# release builds while preserving stack traces for garage diagnostics.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keep class com.odeeby.core.obd.** { *; }
-dontwarn org.slf4j.**
