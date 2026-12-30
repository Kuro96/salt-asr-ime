#!/usr/bin/env bash
set -euo pipefail
out=$(realpath -m "$1")
here=$(cd "$(dirname "$0")" && pwd)
ndk=${LITERT_NDK:-${ANDROID_NDK_HOME:-"$HOME/.cache/salt-asr-work/omni/android-ndk-r28c"}}
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang"
revision=c2e03f26442ab2e4b9e14c3919a85eede2f86d84
work="$out/work/$revision"
mkdir -p "$work/src/lid" "$out/jni/arm64-v8a" "$out/assets"
cd "$work"

# The upstream archive also contains every language pack. Fetch only the library and VAD.
files=(LICENSE src/{compat,context,fbank,ffi,file,kernels,lib,model,no_std_runtime,onnx,par,pool,session,text,tinypar,vad,zapformer}.rs src/lid/{ffi,gemm,mod}.rs)
base="https://raw.githubusercontent.com/dkaraush/tinyasr/$revision"
sources_ok() {
    [[ $(sha256sum "${files[@]}" | sha256sum) == "1d1c9a3a76f89eb6201beef5cd5abf9ffef46d00463a2d34a857cc3b1f10ee20  -" ]]
}
if ! sources_ok 2>/dev/null; then
    args=()
    for file in "${files[@]}"; do args+=(-o "$file" "$base/$file"); done
    curl -fsSL --parallel --parallel-max 6 --retry 3 "${args[@]}"
    sources_ok || { echo "TinyASR source checksum mismatch" >&2; exit 1; }
fi
vad="4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13  silero_vad.onnx.gz"
if ! echo "$vad" | sha256sum -c --status 2>/dev/null; then
    curl -fsSL --retry 3 "$base/models/silero_vad.onnx.gz" -o silero_vad.onnx.gz
    echo "$vad" | sha256sum -c -
fi
gzip -dc silero_vad.onnx.gz > silero_vad.onnx
cp LICENSE "$out/assets/LICENSE-tinyasr.txt"

flags=(--target aarch64-linux-android --edition=2024 -C opt-level=3 -C panic=abort)
rustc "${flags[@]}" --crate-type rlib --crate-name tinyasr --cfg 'feature="std"' src/lib.rs
TINY_VAD="$work/silero_vad.onnx" rustc "${flags[@]}" --crate-type staticlib \
    --extern tinyasr=libtinyasr.rlib "$here/tinyasr/stream.rs"
"$cc" -O2 -shared -fPIC -Wl,-z,defs,-z,max-page-size=16384,--gc-sections,--exclude-libs,ALL -s \
    "$here/tinyasr/recognizer.c" libstream.a -llog -ldl -lm -o "$out/jni/arm64-v8a/libsalt_tinyasr.so"
