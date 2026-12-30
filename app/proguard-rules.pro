# Keep app entry points and custom Views inflated from XML
-keep class com.cr3bridge.app.MainActivity { *; }
-keep class com.cr3bridge.app.Cr3BridgeProvider { *; }
-keep class com.cr3bridge.app.ZoomableImageView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keep class com.cr3bridge.app.HistogramView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Keep ML Kit Face Detection & Vision runtime components
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.vision.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_face.** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-keep class com.google.android.libraries.vision.** { *; }
-keep class com.google.android.odml.** { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar { *; }
-keepclassmembers class * {
    @com.google.android.gms.common.annotation.KeepName *;
}
-keepnames class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Suppress benign warnings from optional GMS/ML Kit annotations
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.android.gms.internal.**
-dontwarn com.google.mlkit.**
