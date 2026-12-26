# Preserve JNI entry points and companion native method signatures for libcomp_core.so
-keep class com.rustcomp.camera.bridge.NativeCompEngine {
    native <methods>;
}
-keep class com.rustcomp.camera.bridge.NativeCompEngine$Companion {
    native <methods>;
}
-keepclasseswithmembernames class * {
    native <methods>;
}
