#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ALIST_SRC="${ALIST_SRC:-$ROOT_DIR/samples/alist}"
GO_BIN="${GO_BIN:-go}"
NDK_DIR="${NDK_DIR:-$HOME/Android/Sdk/ndk/29.0.14206865}"
NDK_TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
OUT_SO="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a/libalist_jni.so"

if [[ ! -d "$ALIST_SRC" ]]; then
  echo "AList source not found at $ALIST_SRC" >&2
  exit 1
fi
GO_BIN="$(command -v "$GO_BIN")"

WORK_DIR="$(mktemp -d /tmp/alist-jni-build.XXXXXX)"
trap 'rm -rf "$WORK_DIR"' EXIT

tar -C "$ALIST_SRC" --exclude=.git -cf - . | tar -C "$WORK_DIR" -xf -
patch --batch --forward -d "$WORK_DIR" -p1 < "$ROOT_DIR/alist-jni/embedded.patch"
mkdir -p "$WORK_DIR/android_jni"
cp "$ROOT_DIR/alist-jni/alist_jni.go" "$WORK_DIR/android_jni/"
cp "$ROOT_DIR/alist-jni/storage_cipher.go" "$WORK_DIR/android_jni/"
cp "$ROOT_DIR/alist-jni/jni_bridge.c" "$WORK_DIR/android_jni/"

ALIST_VERSION="$(git -C "$ALIST_SRC" describe --tags --always --match 'v[0-9]*' 2>/dev/null || echo "3.x-embedded")"
GIT_COMMIT="$(git -C "$ALIST_SRC" rev-parse --short=7 HEAD 2>/dev/null || echo "unknown")"

mkdir -p "$(dirname "$OUT_SO")"

pushd "$WORK_DIR" >/dev/null
export GOOS=android
export GOARCH=arm64
export CGO_ENABLED=1
export CC="$NDK_TOOLCHAIN/aarch64-linux-android31-clang"
export CXX="$NDK_TOOLCHAIN/aarch64-linux-android31-clang++"
export CGO_CFLAGS="-O2"
export CGO_LDFLAGS="-Wl,-z,max-page-size=16384"

LDFLAGS="-w -s -extldflags '-Wl,-z,max-page-size=16384' -X 'github.com/alist-org/alist/v3/internal/conf.Version=${ALIST_VERSION}' -X 'github.com/alist-org/alist/v3/internal/conf.GitCommit=${GIT_COMMIT}'"

"$GO_BIN" build \
  -trimpath \
  -buildmode=c-shared \
  -tags=jsoniter \
  -ldflags="$LDFLAGS" \
  -o "$WORK_DIR/libalist_jni.so" \
  ./android_jni

install -m 644 "$WORK_DIR/libalist_jni.so" "$OUT_SO"
popd >/dev/null

ls -lh "$OUT_SO"
sha256sum "$OUT_SO"
