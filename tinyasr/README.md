# TinyASR Android Native Build

Thin JNI wrapper and build script for [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr)
(Apache License 2.0; Silero VAD is MIT).

- **Source commit:** `ded454fb883c967cbb970a866170ada4b7f85fc9` (library API v10)
- **ABI:** `arm64-v8a` (`aarch64-linux-android`, API level 24+)
- **Output:** `app/src/main/jniLibs/arm64-v8a/libtinyasr.so`
- **Page alignment:** 16 KB ELF segments (`-Wl,-z,max-page-size=16384`) for Android 15/16 compatibility
- **Runtime:** Pure CPU SIMD (`i8mm` / `dotprod` / NEON runtime dispatch) with built-in std threading and big-core CPU affinity pinning (`pin_to_big_cores()` per `tinyasr.h`). Zero external Rust or C++ dependencies.

## Rebuilding

```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$HOME/.cargo/bin:$PATH"
rustup target add aarch64-linux-android
./tinyasr/build-android.sh
```

`build-android.sh` sparse-checks out `dkaraush/tinyasr` (excluding `models/`) into `tinyasr/upstream/` (gitignored), builds `libtinyasr.a`, compiles `tinyasr/jni/tinyasr_jni.c` with the Android NDK toolchain, strips unneeded symbols, and copies the resulting `libtinyasr.so` into `app/src/main/jniLibs/arm64-v8a/libtinyasr.so`.
