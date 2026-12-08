# ONNX Runtime and OpenCV are called back from native code by class and method name.
-keep class ai.onnxruntime.** { *; }
-keep class org.opencv.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn org.opencv.**
# The engine references the desktop OpenCV loader only in tests.
-dontwarn nu.pattern.**
