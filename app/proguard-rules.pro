# Keep AndCode Room entities, DAOs and database implementations
-keep class dev.andcode.workbench.data.Rows** { *; }
-keep class dev.andcode.workbench.data.Store** { *; }
-keep class dev.andcode.workbench.data.AppDatabase** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Keep Android components declared in AndroidManifest
-keep public class dev.andcode.workbench.MainActivity
-keep public class dev.andcode.workbench.PhoneUseService
-keep public class dev.andcode.workbench.TaskRunService
-keep public class * extends android.app.Service
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends android.content.BroadcastReceiver

# Keep kotlinx.serialization models and generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.andcode.**$$serializer { *; }
-keepclassmembers class dev.andcode.** {
    *** Companion;
}
-keepclasseswithmembers class dev.andcode.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep OkHttp / Coroutines / PDFBox reflection targets
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.fontbox.**
-dontwarn com.tom_roush.pdfbox.**
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
