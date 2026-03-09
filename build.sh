#!/bin/bash
# Build Maker Radio Auto APK
cd "$(dirname "$0")"
export JAVA_HOME="/mnt/c/Users/erin/My Notification Android app/java/jdk-17.0.9+9"
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="/home/erin/android-sdk"
./gradlew assembleDebug "$@"
echo ""
echo "APK: app/build/outputs/apk/debug/app-debug.apk"
ls -la app/build/outputs/apk/debug/app-debug.apk 2>/dev/null
