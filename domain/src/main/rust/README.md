# Android native strip reconstruction

Regular Gradle builds use the Canvas fallback and need only the existing Android SDK setup. `-PjmNativeStrips=true` enables the Rust library. Install Android NDK `28.2.13676358` via Android Studio’s SDK Manager (show package details under SDK Tools) or `sdkmanager "ndk;28.2.13676358"`. Install stable Rust via rustup and put the Cargo binaries on `PATH`.

Run from the JMNext root on Windows:

```powershell
cargo install cargo-ndk --version 4.1.2 --locked
rustup target add armv7-linux-androideabi aarch64-linux-android i686-linux-android x86_64-linux-android
.\gradlew.bat :app:assembleDebug -PjmNativeStrips=true
```

On macOS or Linux, use `./gradlew` in place of `.\gradlew.bat`. Gradle builds the shared library at Android API 26 for `armeabi-v7a`, `arm64-v8a`, `x86`, and `x86_64`. The opted-in build fails if Cargo fails or a required library is missing. In the built APK, verify `lib/<abi>/libjm_native_strips.so` for each ABI with Android Studio’s APK Analyzer.

The host reference tests exercise strip order, remainder, independent row padding, small images, and opaque alpha. They require Rust alone:

```powershell
cargo test --locked --manifest-path domain/src/main/rust/Cargo.toml --target-dir domain/build/nativeStripsHost
```

Run the JNI and Android bitmap checks with a connected device or emulator. The instrumentation argument requires the native copy to succeed for eligible inputs:

```powershell
.\gradlew.bat :domain:connectedDebugAndroidTest -PjmNativeStrips=true -Pandroid.testInstrumentationRunnerArguments.requireNativeStrips=true
```
