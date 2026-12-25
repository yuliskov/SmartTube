#!/bin/sh
# Voice-only mode: fetch ONNX Runtime (the build bundled in the sherpa-onnx Android AAR, Apache-2.0 / MIT),
# the ONNX Runtime C headers (official Maven AAR) and the Spleeter 2-stem fp32 vocals model (MIT; fp32 runs
# ~1.4x faster than int8 on 32-bit ARM TVs). Everything is pinned by sha256 and lands in gitignored folders
# of the common module. Only the vocals model is used (see common/src/main/cpp/hm_vocals.c).
set -eu
VER=2.0.3
SHA=4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
MSHA=e26401d9c1801f43c0229731d78d32c2e80085e3aceedeb25f29d2de5fa68ca2
ORT=1.28.0
OSHA=f351a0638696f54b35184290dbc001d66daae17281ad0b548d2c70347d53b8a9
HERE=$(cd "$(dirname "$0")/.." && pwd)
OUT="$HERE/common/src/main/jniLibs"
ASSETS="$HERE/common/src/main/assets/voiceonly"
HDRS="$HERE/common/src/main/cpp/ort"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
if [ ! -f "$ASSETS/vocals.onnx" ]; then
  curl -fL -o "$TMP/m.tar.bz2" "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/sherpa-onnx-spleeter-2stems.tar.bz2"
  echo "$MSHA  $TMP/m.tar.bz2" | shasum -a 256 -c -
  mkdir -p "$TMP/m" "$ASSETS"
  tar -xjf "$TMP/m.tar.bz2" -C "$TMP/m"
  cp "$(find "$TMP/m" -name vocals.onnx -type f | head -1)" "$ASSETS/vocals.onnx"
fi
if [ ! -f "$HDRS/onnxruntime_c_api.h" ]; then
  curl -fL -o "$TMP/o.aar" "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/$ORT/onnxruntime-android-$ORT.aar"
  echo "$OSHA  $TMP/o.aar" | shasum -a 256 -c -
  mkdir -p "$HDRS"
  unzip -o -j -q "$TMP/o.aar" 'headers/*' -d "$HDRS"
fi
if [ ! -f "$OUT/armeabi-v7a/libonnxruntime.so" ]; then
  curl -fL -o "$TMP/s.aar" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VER/sherpa-onnx-$VER.aar"
  echo "$SHA  $TMP/s.aar" | shasum -a 256 -c -
  for abi in arm64-v8a armeabi-v7a; do
    mkdir -p "$OUT/$abi"
    unzip -o -j -q "$TMP/s.aar" "jni/$abi/libonnxruntime.so" -d "$OUT/$abi"
  done
fi
echo "ok"
