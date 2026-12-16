# sherpa-onnx: JNI looks up these Kotlin classes and fields by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# sherpa-onnx's native code calls this callback's invoke(float[]) by name.
-keep class io.github.rdilipkumar.companion.voice.options.AudioChunkCallback { *; }

# commons-compress refers to optional libraries we don't use (we only unpack .tar.bz2).
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.tukaani.xz.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**

# Our JNI bridge to llama.cpp.
-keep class io.github.rdilipkumar.companion.llm.LlamaNative { *; }

-keepclassmembers class rikka.shizuku.Shizuku {
    private static rikka.shizuku.ShizukuRemoteProcess newProcess(java.lang.String[], java.lang.String[], java.lang.String);
}

# Started by name from the shell through Shizuku (app_process), never called from the app's own code.
-keep class io.github.rdilipkumar.companion.record.shell.ShellHands { public static void main(java.lang.String[]); }
