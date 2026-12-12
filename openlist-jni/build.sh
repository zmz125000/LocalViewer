#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OPENLIST_SRC="${OPENLIST_SRC:-$ROOT_DIR/samples/OpenList}"
GO_BIN="${GO_BIN:-go}"
NDK_DIR="${NDK_DIR:-$HOME/Android/Sdk/ndk/29.0.14206865}"
NDK_TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
OUT_SO="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a/libopenlist_jni.so"

if [[ ! -d "$OPENLIST_SRC" ]]; then
  echo "OpenList source not found at $OPENLIST_SRC" >&2
  exit 1
fi
GO_BIN="$(command -v "$GO_BIN")"

# Pin the upstream tree so the build and patch are reproducible from any checkout.
OPENLIST_REV="4b07ca92f8f7676b41003af92fc01817ad82ddb4"
OPENLIST_VERSION="v4.2.10"
WORK_DIR="$(mktemp -d /tmp/openlist-jni-build.XXXXXX)"
trap 'rm -rf "$WORK_DIR"' EXIT

git -C "$OPENLIST_SRC" archive "$OPENLIST_REV" | tar -C "$WORK_DIR" -xf -
patch --batch --forward -d "$WORK_DIR" -p1 < "$ROOT_DIR/openlist-jni/embedded.patch"
mkdir -p "$WORK_DIR/android_jni"
cp "$ROOT_DIR/openlist-jni/openlist_jni.go" "$WORK_DIR/android_jni/"
cp "$ROOT_DIR/openlist-jni/storage_cipher.go" "$WORK_DIR/android_jni/"
cp "$ROOT_DIR/openlist-jni/jni_bridge.c" "$WORK_DIR/android_jni/"

mkdir -p "$(dirname "$OUT_SO")"

pushd "$WORK_DIR" >/dev/null
export GOOS=android
export GOARCH=arm64
export CGO_ENABLED=1
export CC="$NDK_TOOLCHAIN/aarch64-linux-android31-clang"
export CXX="$NDK_TOOLCHAIN/aarch64-linux-android31-clang++"
export CGO_CFLAGS="-O2"
export CGO_LDFLAGS="-Wl,-z,max-page-size=16384"

LDFLAGS="-w -s -extldflags '-Wl,-z,max-page-size=16384' -X 'github.com/OpenListTeam/OpenList/v4/internal/conf.Version=${OPENLIST_VERSION}' -X 'github.com/OpenListTeam/OpenList/v4/internal/conf.GitCommit=${OPENLIST_REV:0:7}'"

"$GO_BIN" build \
  -trimpath \
  -buildmode=c-shared \
  -tags=jsoniter,sqlite_cgo_compat \
  -ldflags="$LDFLAGS" \
  -o "$WORK_DIR/libopenlist_jni.so" \
  ./android_jni

install -m 644 "$WORK_DIR/libopenlist_jni.so" "$OUT_SO"
popd >/dev/null

ls -lh "$OUT_SO"
sha256sum "$OUT_SO"
