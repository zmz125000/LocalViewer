# AList native library

The `arm64-v8a` JNI library bundles **AList v3** (`github.com/alist-org/alist/v3`),
compiled as a stripped Go `c-shared` library via [`alist-jni/`](../../../../alist-jni/).
It keeps all AList drivers and serves WebDAV, signed driver file URLs, and the
storage-management API. The embedded build uses SQLite and has no web frontend.
The AList APK packages its native libraries with ZIP compression.

Build environment: Linux x86_64, Go `1.25.0`, Android NDK `29.0.14206865`,
Android API 31 (`aarch64-linux-android31-clang`). All ELF `LOAD` segments have
16 KiB (`0x4000`) alignment.

To rebuild with the upstream source at `samples/alist` (AList `v3.66.0`, commit
`92e745360766cce32564f94a468cb576f577d27e`):

```bash
./alist-jni/build.sh
```

Bundled library SHA-256 checksum:

```text
3783ac4073216e8f21243e52788c0473431b4d8b50ea4c531c3215bb5453fff6  libalist_jni.so
```
