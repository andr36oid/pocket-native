#!/bin/bash
# build.sh <out.apk> <scratch dir> <certificate basename> [console recompiler output]
# Requires Rust with aarch64-linux-android and Android SDK/NDK on a Linux host.
# ANDROID_SDK_ROOT and ANDROID_NDK_HOME point to the installed toolchains.
set -euo pipefail

out=$(realpath -m "${1:?output APK}")
scratch=$(realpath -m "${2:?scratch directory}")
key=$(realpath -m "${3:?certificate basename}")
repo=$(cd "$(dirname "$0")/../.." && pwd)
: "${ANDROID_SDK_ROOT:?Android SDK directory}"
: "${ANDROID_NDK_HOME:?Android NDK directory}"
export BUILD_TOOLS_BIN="${BUILD_TOOLS_BIN:-$ANDROID_SDK_ROOT/build-tools/36.0.0}"
export ANDROID_JAR="${ANDROID_JAR:-$ANDROID_SDK_ROOT/platforms/android-34/android.jar}"
ndk="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk/aarch64-linux-android30-clang"
export CC_aarch64_linux_android="$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
export AR_aarch64_linux_android="$ndk/llvm-ar"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$scratch/target}"
export CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-24}"
export TMPDIR="$scratch"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Djava.io.tmpdir=$scratch"
mkdir -p "$scratch" "$(dirname "$out")"
work=$(mktemp -d "$scratch/player.XXXXXX")
cd "$repo"
packages=(-p pocket-native-android)
if [[ -n ${4:-} ]]; then packages+=(-p recomp3ds); fi
cargo build --locked --release --target aarch64-linux-android "${packages[@]}"
"$ndk/llvm-strip" -o "$work/libpocketnative.so" "$CARGO_TARGET_DIR/aarch64-linux-android/release/libpocketnative.so"
if [[ -n ${4:-} ]]; then
    "$ndk/llvm-strip" -o "$4" "$CARGO_TARGET_DIR/aarch64-linux-android/release/3dsrecomp"
fi

mkdir -p "$work/assets/titles"
for profile in titles/*/profile.toml; do
    mkdir -p "$work/assets/$(dirname "$profile")"
    cp "$profile" "$work/assets/$profile"
done
shopt -s nullglob
for override in titles/*/overrides/*.c; do
    mkdir -p "$work/assets/$(dirname "$override")"
    cp "$override" "$work/assets/$override"
done
cp LICENSE CREDITS.md NOTICE.andr36oid.txt assets/fonts/OFL.txt "$work/assets/"
cp scripts/android/compatibility.tsv "$work/assets/"
python3 tools/third_party.py "$work/assets/THIRD_PARTY_LICENSES.txt" pocket-native-android aarch64-linux-android
bash scripts/android/make_apk.sh org.andr36oid.pocketnative 'Pocket Native' "$work/libpocketnative.so" "$work/assets" "$out" "$key"
printf '%s\n' "$out"
