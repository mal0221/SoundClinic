# SoundClinic ProGuard / R8 release configuration
# Preserve source file & line numbers for readable crash diagnostics
-keepattributes SourceFile,LineNumberTable

# Keep SoundClinic immutable domain models and enums serialized in SessionJsonCodec
-keep class com.soundclinic.model.** { *; }
-keep class com.soundclinic.app.data.SessionSummary { *; }

# Keep enum values() / valueOf(String) used for JSON schema deserialization
-keepclassmembers enum com.soundclinic.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep AndroidViewModel constructors invoked reflectively by ViewModelProvider
-keep public class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}
