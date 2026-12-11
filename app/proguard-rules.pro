# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class org.applebush.lookout.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class org.applebush.lookout.data.** { *; }
# Retrofit
-keepattributes Signature, Exceptions
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
# Embedded Tailscale (gomobile): Go calls back into these classes by name over JNI.
-keep class go.** { *; }
-keep class tsbridge.** { *; }
