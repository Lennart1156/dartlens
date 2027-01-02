#!/usr/bin/env bash
# Local (user-space) build toolchain download. Does not install system packages.
set -e
mkdir -p "$HOME/tools"
cd "$HOME/tools"
echo "[1/3] JDK 17"
curl -fsSL -o jdk17.tar.gz "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
mkdir -p jdk && tar -xzf jdk17.tar.gz -C jdk --strip-components=1
rm -f jdk17.tar.gz
echo "JDK_DONE"
echo "[2/3] Android command line tools"
curl -fsSL -o cmdline-tools.zip "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
mkdir -p android-sdk/cmdline-tools && unzip -q -o cmdline-tools.zip -d android-sdk/cmdline-tools && rm -rf android-sdk/cmdline-tools/latest && mv android-sdk/cmdline-tools/cmdline-tools android-sdk/cmdline-tools/latest
rm -f cmdline-tools.zip
echo "CMDLINE_DONE"
echo "[3/3] Gradle 8.11.1"
curl -fsSL -o gradle.zip "https://services.gradle.org/distributions/gradle-8.11.1-bin.zip"
unzip -q -o gradle.zip
rm -f gradle.zip
echo "GRADLE_DONE"
