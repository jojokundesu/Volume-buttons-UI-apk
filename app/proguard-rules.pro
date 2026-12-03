# Keep the accessibility service (also referenced from the manifest).
-keep class com.volumebuttonsui.app.VolumeEdgeAccessibilityService { *; }
-keep class com.volumebuttonsui.app.MainActivity { *; }

# Custom views are instantiated programmatically; keep their constructors.
-keepclassmembers class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Kotlin metadata
-keepattributes *Annotation*
-keep class kotlin.Metadata { *; }