# kotlinx.serialization keeps generated serializers itself via its bundled rules.

# sherpa-onnx: the native library reads these Kotlin config classes' fields by name over JNI.
-keep class com.k2fsa.sherpa.onnx.** { *; }
