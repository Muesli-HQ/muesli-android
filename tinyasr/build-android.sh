#!/usr/bin/env bash
set -euo pipefail

TINYASR_REPO="${TINYASR_REPO:-https://github.com/dkaraush/tinyasr.git}"
TINYASR_COMMIT="${TINYASR_COMMIT:-ded454fb883c967cbb970a866170ada4b7f85fc9}"
ANDROID_API="${ANDROID_API:-24}"
RUST_TOOLCHAIN="${RUST_TOOLCHAIN:-1.97.1}"

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
UPSTREAM_DIR="${TINYASR_UPSTREAM_DIR:-$SCRIPT_DIR/upstream}"
OUT_DIR="$REPO_ROOT/app/src/main/jniLibs/arm64-v8a"
OUT_SO="$OUT_DIR/libtinyasr.so"

ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -d "$ANDROID_HOME/ndk" ]]; then
    ANDROID_NDK_HOME="$(ls -1d "$ANDROID_HOME"/ndk/* | sort -V | tail -n 1)"
  fi
fi
if [[ -z "${ANDROID_NDK_HOME:-}" || ! -d "$ANDROID_NDK_HOME" ]]; then
  echo "ERROR: ANDROID_NDK_HOME not found under $ANDROID_HOME/ndk" >&2
  exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
HOST_ARCH="$(uname -m)"
case "$HOST_OS" in
  darwin) NDK_HOST="darwin-x86_64" ;;
  linux)  NDK_HOST="linux-x86_64" ;;
  *) echo "Unsupported host OS: $HOST_OS" >&2; exit 1 ;;
esac

TOOLCHAIN_BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$NDK_HOST/bin"
CC="$TOOLCHAIN_BIN/aarch64-linux-android${ANDROID_API}-clang"
AR="$TOOLCHAIN_BIN/llvm-ar"
STRIP="$TOOLCHAIN_BIN/llvm-strip"
READELF="$TOOLCHAIN_BIN/llvm-readelf"

if [[ ! -x "$CC" ]]; then
  echo "ERROR: NDK compiler not found at $CC" >&2
  exit 1
fi

# Fetch pinned upstream source (sparse, excluding large models/ directory)
if [[ ! -d "$UPSTREAM_DIR/.git" ]]; then
  echo "Cloning $TINYASR_REPO @ $TINYASR_COMMIT into $UPSTREAM_DIR (sparse)..."
  mkdir -p "$(dirname "$UPSTREAM_DIR")"
  git clone --filter=blob:none --no-checkout --sparse "$TINYASR_REPO" "$UPSTREAM_DIR"
  git -C "$UPSTREAM_DIR" sparse-checkout set --no-cone Cargo.toml LICENSE README.md include src
  git -C "$UPSTREAM_DIR" fetch --depth 1 origin "$TINYASR_COMMIT"
  git -C "$UPSTREAM_DIR" checkout --detach "$TINYASR_COMMIT"
else
  CURRENT_HEAD="$(git -C "$UPSTREAM_DIR" rev-parse HEAD)"
  if [[ "$CURRENT_HEAD" != "$TINYASR_COMMIT" ]]; then
    echo "Updating $UPSTREAM_DIR to $TINYASR_COMMIT..."
    git -C "$UPSTREAM_DIR" fetch --depth 1 origin "$TINYASR_COMMIT"
    git -C "$UPSTREAM_DIR" checkout --detach "$TINYASR_COMMIT"
  fi
fi

# Ensure Rust target is installed
if rustup toolchain list | grep -q "^${RUST_TOOLCHAIN}"; then
  CARGO_CMD=(cargo "+$RUST_TOOLCHAIN")
else
  CARGO_CMD=(cargo)
fi

echo "Building libtinyasr.a for aarch64-linux-android using ${CARGO_CMD[*]}..."
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC" \
CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$AR" \
CC_aarch64_linux_android="$CC" \
AR_aarch64_linux_android="$AR" \
  "${CARGO_CMD[@]}" build \
  --manifest-path "$UPSTREAM_DIR/Cargo.toml" \
  --release \
  --features c-api \
  --target aarch64-linux-android

LIB_A="$UPSTREAM_DIR/target/aarch64-linux-android/release/libtinyasr.a"
if [[ ! -f "$LIB_A" ]]; then
  echo "ERROR: Expected static library at $LIB_A" >&2
  exit 1
fi

mkdir -p "$OUT_DIR"
echo "Linking libtinyasr.so with 16KB ELF page alignment..."
"$CC" -shared -fPIC -O2 \
  -I"$UPSTREAM_DIR/include" \
  -Wl,-z,max-page-size=16384 \
  -Wl,--gc-sections \
  -Wl,-soname,libtinyasr.so \
  "$SCRIPT_DIR/jni/tinyasr_jni.c" \
  "$LIB_A" \
  -lm -ldl -llog -lc \
  -o "$OUT_SO"

"$STRIP" --strip-unneeded "$OUT_SO"

echo "Built $OUT_SO:"
ls -lh "$OUT_SO"
"$READELF" -l "$OUT_SO" | grep -A 1 "LOAD" | head -n 12
