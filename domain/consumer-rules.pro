# 本模块的混淆规则，随模块一起提供给使用方。

# 备份文件结构经 Gson 读写，字段名即 JSON 键
-keep class com.par9uet.jm.domain.store.BackupMeta { *; }
-keep class com.par9uet.jm.domain.store.BackupFile { *; }
-keep class com.par9uet.jm.domain.store.BackupContentOptions { *; }
-keep class com.par9uet.jm.domain.store.ComicCacheBackup { *; }

# WorkManager 按类名反射实例化 Worker
-keep class * extends androidx.work.ListenableWorker { *; }
-dontwarn androidx.work.**

# Rust 的 JNI 导出符号依赖类名和方法名。
-keepclasseswithmembernames class com.par9uet.jm.domain.image.NativeStrips {
    native int nativeRestore(android.graphics.Bitmap, int);
    native int nativeCopy(android.graphics.Bitmap, android.graphics.Bitmap, int, boolean);
}
