#!/usr/bin/env bash
# Setup script: downloads Gradle wrapper jar and builds the APK.
# Requirements: JDK 17+, Android SDK, ADB

set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR"

WRAPPER_JAR="gradle/wrapper/gradle-wrapper.jar"
WRAPPER_URL="https://github.com/gradle/gradle/raw/v8.2.0/gradle/wrapper/gradle-wrapper.jar"

if [ ! -f "$WRAPPER_JAR" ]; then
    echo "Downloading gradle-wrapper.jar..."
    curl -fL "$WRAPPER_URL" -o "$WRAPPER_JAR"
fi

chmod +x gradlew

echo "Building debug APK..."
./gradlew assembleDebug

APK="app/build/outputs/apk/debug/app-debug.apk"
echo ""
echo "Build complete: $APK"
echo ""
echo "To deploy:"
echo "  adb install -r $APK"
echo "  adb shell am start -n com.binancedisplay/.MainActivity"
