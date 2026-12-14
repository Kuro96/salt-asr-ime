#!/usr/bin/env bash
set -euo pipefail
output=$(realpath -m "$1")
work=${SALT_LITERT_BUILD:-"$HOME/.cache/salt-asr-work/omni"}
here=$(cd "$(dirname "$0")" && pwd)
revision=a6284a6b47e54eb410e0551e4eb7357c18c085e7
digest=194995b2f8251f89b5353d7c2572e1e75fe134543dd24695d23e1ae5fd2505ec
export ANDROID_NDK_HOME=${LITERT_NDK:-${ANDROID_NDK_HOME:-"$work/android-ndk-r28c"}}
test -f "$ANDROID_NDK_HOME/source.properties" || { echo "Set LITERT_NDK to Android NDK r28c" >&2; exit 1; }
mkdir -p "$work"
cd "$work"
src=LiteRT-LM-main
if [[ -d "$src" && ! -f "$src/.salt-$revision" ]]; then
    src="LiteRT-LM-$revision"
fi
if [[ ! -f "$src/.salt-$revision" ]]; then
    if [[ ! -f litertlm.tar.gz ]]; then
        curl -fLsS --retry 2 "https://codeload.github.com/google-ai-edge/LiteRT-LM/tar.gz/$revision" -o litertlm.tar.gz.part
        echo "$digest  litertlm.tar.gz.part" | sha256sum -c -
        mv litertlm.tar.gz.part litertlm.tar.gz
    else
        echo "$digest  litertlm.tar.gz" | sha256sum -c -
    fi
    mkdir -p "$src"
    tar -xzf litertlm.tar.gz --strip-components=1 -C "$src"
    # Target minSdk 28; the external NDK rule otherwise links Android 11 unwind symbols.
    sed -i '/^    path = ANDROID_NDK_PATH,/a\    api_level = 28,' "$src/WORKSPACE"
    touch "$src/.salt-$revision"
fi
cd "$src"
mkdir -p omni/salt
cp "$here"/litert/{BUILD,recognizer.cc,speaker_features.cc} omni/salt/
export PATH="$work:$PATH"
for abi in arm64-v8a x86_64; do
    case $abi in
        arm64-v8a) arch=arm64 ;;
        x86_64) arch=x86_64 ;;
        *) exit 2 ;;
    esac
    bazel --output_user_root="$work/b" --host_jvm_args=-Xmx3200m build -c opt \
        --config=android_"$arch" --jobs="${SALT_JOBS:-7}" --copt=-O2 //omni/salt:libsalt_litert.so
    mkdir -p "$output/$abi"
    "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" \
        -o "$output/$abi/libsalt_litert.so" bazel-bin/omni/salt/libsalt_litert.so
done
