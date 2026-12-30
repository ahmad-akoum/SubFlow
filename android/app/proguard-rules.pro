# Sherpa reads Kotlin configuration and result fields by name from native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# ONNX Runtime constructs Java tensor types by name from its native bridge.
-keep class ai.onnxruntime.** { *; }
