#!/bin/sh
# Voice-only mode: fetch the sherpa-onnx native libraries (Apache-2.0) and the Spleeter 2-stem
# fp32 model (MIT; fp32 runs ~1.4x faster than int8 on 32-bit ARM TVs). Both are pinned by sha256 and land in gitignored folders of the common module.
set -eu
VER=2.0.3
SHA=4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
MSHA=e26401d9c1801f43c0229731d78d32c2e80085e3aceedeb25f29d2de5fa68ca2
HERE=$(cd "$(dirname "$0")/.." && pwd)
OUT="$HERE/common/src/main/jniLibs"
ASSETS="$HERE/common/src/main/assets/voiceonly"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
if [ ! -f "$ASSETS/vocals.onnx" ]; then
  curl -fL -o "$TMP/m.tar.bz2" "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/sherpa-onnx-spleeter-2stems.tar.bz2"
  echo "$MSHA  $TMP/m.tar.bz2" | shasum -a 256 -c -
  mkdir -p "$TMP/m" "$ASSETS"
  tar -xjf "$TMP/m.tar.bz2" -C "$TMP/m"
  for f in vocals.onnx accompaniment.onnx; do cp "$(find "$TMP/m" -name "$f" -type f | head -1)" "$ASSETS/$f"; done
fi
if [ -f "$OUT/armeabi-v7a/libsherpa-onnx-c-api.so" ]; then echo "native libs already present"; exit 0; fi
curl -fL -o "$TMP/s.aar" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VER/sherpa-onnx-$VER.aar"
echo "$SHA  $TMP/s.aar" | shasum -a 256 -c -
for abi in arm64-v8a armeabi-v7a; do
  mkdir -p "$OUT/$abi"
  unzip -o -j -q "$TMP/s.aar" "jni/$abi/libsherpa-onnx-c-api.so" "jni/$abi/libonnxruntime.so" -d "$OUT/$abi"
done
echo "ok"
