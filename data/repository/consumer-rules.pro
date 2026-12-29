# JNI symbols and the two callbacks invoked from the Rust worker threads.
-keep class com.par9uet.jm.data.repository.nativecore.NativeCore { native <methods>; }
-keep class com.par9uet.jm.data.repository.nativecore.NativeReply { *; }
-keep class com.par9uet.jm.data.network.model.** { *; }
-keep class com.par9uet.jm.data.database.model.** { *; }
-keep,allowobfuscation,allowoptimization class * extends com.google.gson.reflect.TypeToken
