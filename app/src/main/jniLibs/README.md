# AList native library

The `arm64-v8a` JNI library bundles **AList v3** (`github.com/alist-org/alist/v3`),
compiled as a Go `c-shared` library via [`alist-jni/`](../../../../alist-jni/).

Build environment: Linux x86_64, Go `1.25.0`, Android NDK `29.0.14206865`,
Android API 31 (`aarch64-linux-android31-clang`). All ELF `LOAD` segments have
16 KiB (`0x4000`) alignment.

To rebuild from `samples/alist`:

```bash
./alist-jni/build.sh
```

Bundled library SHA-256 checksum:

```text
577a9b79e56b0f38a241ab899e49cefaa3ca12dcf935bc59cb6fe65480bf7b23  libalist_jni.so
```
