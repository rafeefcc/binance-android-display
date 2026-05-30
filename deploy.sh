#!/usr/bin/env bash
# Quick build + ADB deploy script
set -e
cd "$(dirname "$0")"

./gradlew assembleDebug

APK="app/build/outputs/apk/debug/app-debug.apk"
echo "Installing..."
adb install -r "$APK"

echo "Launching..."
adb shell am start -n com.binancedisplay/.MainActivity

# Keep screen on and set landscape via ADB
adb shell settings put system screen_off_timeout 2147483647
echo "Done. Screen timeout set to maximum."
