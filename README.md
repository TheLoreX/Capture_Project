# Capture

Android-first application built with Tauri 2, Rust, React, TypeScript, and Vite.

## Prerequisites

- Node.js and npm
- Rust stable with the `aarch64-linux-android` target
- Android Studio with Android SDK, NDK, and an Android emulator or a USB-debuggable Android device
- Java from Android Studio's bundled runtime (`jbr`)
- Visual Studio C++ Build Tools on Windows, required by Rust's Windows host compiler

Set `JAVA_HOME`, `ANDROID_HOME` (or `ANDROID_SDK_ROOT`), and `NDK_HOME` before Android commands. On Windows, add `%USERPROFILE%\.cargo\bin` to `PATH`.

## Run on Android

```powershell
npm install
npm run tauri android init
npm run tauri android dev
```

Start an emulator first, or connect an Android device with USB debugging enabled. Android changes under `src-tauri/gen/android` are generated; use `src-tauri/tauri.conf.json` and `src-tauri/src` for the Tauri app configuration and shared Rust code. Add Kotlin integrations in the generated Android app only when a native API is needed.

## Build a debug APK

```powershell
npm run tauri android build -- --debug --apk --target aarch64
```

The React UI is mobile-first and uses safe-area insets. Keep shared features in the React and Rust layers; isolate Android-only APIs in Kotlin so other platforms can be added later without changing shared app behavior.
