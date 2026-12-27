#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -n "${ANDROID_SDK_ROOT:-}" && -d "${ANDROID_SDK_ROOT}/ndk" ]]; then
    export ANDROID_SDK_ROOT
elif [[ -d "$HOME/Android/Sdk" ]]; then
    export ANDROID_SDK_ROOT="$HOME/Android/Sdk"
fi
export ANDROID_HOME="$ANDROID_SDK_ROOT"
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    ANDROID_NDK_HOME="$(ls -d "$ANDROID_SDK_ROOT/ndk/"* 2>/dev/null | sort -V | tail -n 1 || true)"
    export ANDROID_NDK_HOME
fi

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    echo "error: ANDROID_NDK_HOME not set and no NDK found under $ANDROID_SDK_ROOT/ndk" >&2
    exit 1
fi

OUT_SO="$ROOT/android/app/src/main/jniLibs/arm64-v8a/libblood_keyboard.so"
mkdir -p "$(dirname "$OUT_SO")"

echo "==> Building Blood Android cdylib ($OUT_SO)"
(cd "$ROOT/blood-core" && blood build --emit cdylib --target android-arm64 -o "$OUT_SO")

echo "==> Building Android debug APK"
(cd "$ROOT/android" && gradle assembleDebug)

APK="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
echo "==> Done: $APK"
ls -lh "$OUT_SO" "$APK"
