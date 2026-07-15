# keep kotlinx serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.masync.app.**$$serializer { *; }
-keepclassmembers class com.masync.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.masync.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}