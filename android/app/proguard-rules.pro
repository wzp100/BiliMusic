-keepattributes Signature
-keepattributes *Annotation*
-keep class com.hanversion.bilimusic.android.model.** { *; }

# kotlinx.serialization
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.hanversion.bilimusic.android.**$$serializer { *; }
-keepclassmembers class com.hanversion.bilimusic.android.** {
    *** Companion;
}
-keepclasseswithmembers class com.hanversion.bilimusic.android.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
