#!/usr/bin/env bash
# Downloads the on-device "Hey Maya" wake-word engine (sherpa-onnx, Apache-2.0) and its
# keyword-spotting model (English zipformer, 3.3M params). These binaries are not kept in git.
# Run once after cloning, before building the app:  tools/fetch-wake-word.sh
set -euo pipefail

SHERPA_VERSION="2.0.1"
AAR_SHA256="a8d09d1d32f3eb8520482c6d3d43fae674681c5b050385967c70a3c2c9bf0ee7"
# Note: use this full package, not its "-mobile" variant. The "-mobile" encoder crashes in
# sherpa-onnx (Reshape error in /downsample) on every version tried (1.12.40, 1.13.8, 2.0.1).
MODEL="sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
MODEL_SHA256="f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a"

root="$(cd "$(dirname "$0")/.." && pwd)"
libs="$root/android/libs"
assets="$root/android/src/main/assets/kws"
aar="$libs/sherpa-onnx-$SHERPA_VERSION.aar"
mkdir -p "$libs" "$assets"

sha_ok() { echo "$2  $1" | sha256sum --check --status 2>/dev/null || echo "$2  $1" | shasum -a 256 --check --status; }

if [[ -f "$aar" ]] && sha_ok "$aar" "$AAR_SHA256"; then
  echo "sherpa-onnx $SHERPA_VERSION AAR already present"
else
  echo "Downloading sherpa-onnx $SHERPA_VERSION AAR (~50 MB)..."
  curl -fsSL -o "$aar.part" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$SHERPA_VERSION/sherpa-onnx-$SHERPA_VERSION.aar"
  sha_ok "$aar.part" "$AAR_SHA256" || { echo "Checksum mismatch for the AAR" >&2; rm -f "$aar.part"; exit 1; }
  mv "$aar.part" "$aar"
fi

if [[ -f "$assets/encoder.int8.onnx" && -f "$assets/tokens.txt" && "$(cat "$assets/.model" 2>/dev/null)" == "$MODEL" ]]; then
  echo "Wake-word model already present"
else
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  echo "Downloading keyword-spotting model (~17 MB)..."
  curl -fsSL -o "$tmp/model.tar.bz2" "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/$MODEL.tar.bz2"
  sha_ok "$tmp/model.tar.bz2" "$MODEL_SHA256" || { echo "Checksum mismatch for the model" >&2; exit 1; }
  tar -xjf "$tmp/model.tar.bz2" -C "$tmp"
  cp "$tmp/$MODEL/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx" "$assets/encoder.int8.onnx"
  cp "$tmp/$MODEL/decoder-epoch-12-avg-2-chunk-16-left-64.onnx" "$assets/decoder.onnx"
  cp "$tmp/$MODEL/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx" "$assets/joiner.int8.onnx"
  cp "$tmp/$MODEL/tokens.txt" "$assets/tokens.txt"
  echo "$MODEL" > "$assets/.model"
fi
echo "Done. The wake phrases themselves are in android/src/main/assets/kws/keywords.txt (kept in git)."
