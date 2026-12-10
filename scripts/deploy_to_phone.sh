#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
if [ ! -f "$APK" ]; then
    APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
fi
MODELS_SRC="${FACEFUSION_MODELS_SRC:-$HOME/facefusion/.assets/models}"
PHONE_DIR="/sdcard/Android/data/com.local.morphoface/files/models"

echo "=== 1. Checking connected Android device (OnePlus 15) ==="
adb devices

echo "=== 2. Installing APK: $APK ==="
adb install -r "$APK"

echo "=== 3. Pushing Core + Flagship ONNX models to phone ==="
adb shell "mkdir -p $PHONE_DIR"

MODELS=(
    "yunet_2023_mar.onnx"
    "arcface_w600k_r50.onnx"
    "hyperswap_1a_256.onnx"
    "nsfw_2.onnx"
)

for m in "${MODELS[@]}"; do
    if [ -f "$MODELS_SRC/$m" ]; then
        echo "Pushing $m ..."
        adb push "$MODELS_SRC/$m" "$PHONE_DIR/$m"
    else
        echo "SKIP (not found): $m"
    fi
done

echo "=== Done! Launching FaceFusion QNN on phone ==="
adb shell am start -n com.local.morphoface/com.local.facefusionandroid.MainActivity
