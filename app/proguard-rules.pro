# Keep JNI entrypoints, AIDL stubs, and sherpa-onnx native wrappers
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.localcore.app.engine.LlamaNative { *; }
-keep interface com.localcore.app.engine.LlamaNative$TokenCallback { *; }
-keep class com.localcore.sdk.aidl.** { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**
-dontwarn org.apache.commons.compress.**
