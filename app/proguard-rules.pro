# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class tv.tellyport.data.**$$serializer { *; }
-keepclassmembers class tv.tellyport.data.** {
    *** Companion;
}
-keepclasseswithmembers class tv.tellyport.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Shizuku UserService instantiated reflectively inside Shizuku's process
-keep class tv.tellyport.shizuku.ForceStopUserService { *; }
-keep class tv.tellyport.shizuku.IForceStopService$** { *; }

# Keep LibtailscaleStatusParser kotlinx.serialization DTOs and optional gomobile AAR JNI bindings
-keep,includedescriptorclasses class tv.tellyport.vpn.**$$serializer { *; }
-keepclassmembers class tv.tellyport.vpn.** {
    *** Companion;
}
-keepclasseswithmembers class tv.tellyport.vpn.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class tv.tellyport.tailscaleengine.** { *; }
-keep class go.** { *; }
-dontwarn tv.tellyport.tailscaleengine.**
-dontwarn go.**


