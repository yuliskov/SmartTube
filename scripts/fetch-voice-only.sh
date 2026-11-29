#!/bin/sh
# Voice-only mode: fetch the sherpa-onnx native libraries (Apache-2.0) and the Spleeter 2-stem
# int8 model (MIT). Both are pinned by sha256 and land in gitignored folders of the common module.
set -eu
VER=2.0.3
SHA=4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
MSHA=c5dc8edfa08cc9a6d82670fcca15cfe671e446385e1a28c9da8c1816d238ea17
HERE=$(cd "$(dirname "$0")/.." && pwd)
OUT="$HERE/common/src/main/jniLibs"
ASSETS="$HERE/common/src/main/assets/voiceonly"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
if [ ! -f "$ASSETS/vocals.int8.onnx" ]; then
  curl -fL -o "$TMP/m.tar.bz2" "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/sherpa-onnx-spleeter-2stems-int8.tar.bz2"
  echo "$MSHA  $TMP/m.tar.bz2" | shasum -a 256 -c -
  mkdir -p "$TMP/m" "$ASSETS"
  tar -xjf "$TMP/m.tar.bz2" -C "$TMP/m"
  for f in vocals.int8.onnx accompaniment.int8.onnx; do cp "$(find "$TMP/m" -name "$f" -type f | head -1)" "$ASSETS/$f"; done
fi
if [ -f "$OUT/armeabi-v7a/libsherpa-onnx-c-api.so" ]; then echo "native libs already present"; exit 0; fi
curl -fL -o "$TMP/s.aar" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VER/sherpa-onnx-$VER.aar"
echo "$SHA  $TMP/s.aar" | shasum -a 256 -c -
for abi in arm64-v8a armeabi-v7a; do
  mkdir -p "$OUT/$abi"
  unzip -o -j -q "$TMP/s.aar" "jni/$abi/libsherpa-onnx-c-api.so" "jni/$abi/libonnxruntime.so" -d "$OUT/$abi"
done
echo "ok"
