#!/bin/bash
# Runs in the offline container. The volume is the only persistent write location.
set -euo pipefail
export HOME="$PWD"
root="$HOME/build/orca-android"
test "$(git get-tar-commit-id < /input/engine.tar)" = 4dc0120bb59e1c38afa74cbd604cfc3a7ebab072
test "$(git get-tar-commit-id < /input/port.tar)" = f2dde7a946cf365bfc9025271c19ce50438d6ae4
if [ ! -f .prepared ]; then
    mkdir -p Android/Sdk/ndk src-orca
    awk '{print $2 "  /cache/" $1}' /overlay/sources.lock | sha256sum --check
    unzip -qo /cache/ndk.zip -d Android/Sdk/ndk
    ln -sfn android-ndk-r28c Android/Sdk/ndk/28.2.13676358
    tar xf /input/engine.tar -C src-orca
    tar xf /input/port.tar
    python3 /overlay/prepare.py
    touch .prepared
fi
export ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/28.2.13676358"
export CMAKE_BUILD_PARALLEL_LEVEL=6
# These targets only need the static libraries. Skip rebuilding GNU info manuals.
export MAKEFLAGS="MAKEINFO=true"
cmake -G Ninja -S android/deps -B "$root/deps" \
    -DCMAKE_TOOLCHAIN_FILE="$PWD/android/android-toolchain.cmake" -DCMAKE_BUILD_TYPE=Release
cmake --build "$root/deps" --target deps -- -j2 -k 3
touch .deps-done
