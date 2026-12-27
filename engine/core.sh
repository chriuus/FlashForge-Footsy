#!/bin/bash
set -euo pipefail
export HOME="$PWD"
test -f .deps-done
export ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/28.2.13676358"
root="$HOME/build/orca-android"
if [ ! -f .core-prepared ]; then
    python3 /overlay/core.py
    touch .core-prepared
fi
cmake -G Ninja -S android/core -B "$root/core" \
    -DCMAKE_TOOLCHAIN_FILE="$PWD/android/android-toolchain.cmake" -DCMAKE_BUILD_TYPE=Release
cmake --build "$root/core" --target footsy_orca -- -j"${JOBS:-10}" -k 3
bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
"$bin/llvm-strip" --strip-unneeded -o libfootsy_orca.so "$root/core/libfootsy_orca.so"
"$bin/llvm-readelf" -d libfootsy_orca.so | grep NEEDED
"$bin/llvm-nm" -D --defined-only libfootsy_orca.so | grep Java_
