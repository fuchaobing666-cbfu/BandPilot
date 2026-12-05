# 手环 SDK 与 Shizuku 都大量使用反射/AIDL，保留类名与方法
-keep class com.xiaomi.xms.wearable.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class com.android.internal.telephony.** { *; }
-keep class android.net.ITetheringManager** { *; }
-dontwarn com.xiaomi.xms.wearable.**
-dontwarn rikka.shizuku.**
