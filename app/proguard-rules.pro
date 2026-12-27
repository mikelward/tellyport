# Keep kotlinx.serialization serializers across all app packages (data, vpn, update, etc.)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class tv.tellyport.**$$serializer { *; }
-keepclassmembers class tv.tellyport.** {
    *** Companion;
}
-keepclasseswithmembers class tv.tellyport.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Shizuku UserService and AIDL interface instantiated reflectively inside Shizuku's process
-keep class tv.tellyport.shizuku.ForceStopUserService { *; }
-keep class tv.tellyport.shizuku.IForceStopService { *; }
-keep class tv.tellyport.shizuku.IForceStopService$** { *; }

# Keep optional gomobile Tailscale AAR JNI bindings
-keep class tv.tellyport.tailscaleengine.** { *; }
-keep class go.** { *; }
-dontwarn tv.tellyport.tailscaleengine.**
-dontwarn go.**


