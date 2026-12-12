#!/usr/bin/env bash
# Downloads Awaken's on-device neural voice (Kokoro-82M v1.0 int8 via sherpa-onnx) into the app.
# Model files are >100 MB so they are fetched at build time instead of living in git.
set -euo pipefail
cd "$(dirname "$0")/.."
SHERPA=1.13.8
AAR=app/libs/sherpa-onnx-static-link-onnxruntime-$SHERPA.aar
OUT=app/src/main/assets/tts
mkdir -p app/libs "$OUT"
if [ ! -s "$AAR" ]; then
  curl -fsSL -o "$AAR" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$SHERPA/sherpa-onnx-static-link-onnxruntime-$SHERPA.aar"
fi
if [ ! -s "$OUT/model.int8.onnx" ]; then
  tmp=$(mktemp -d)
  curl -fsSL -o "$tmp/k.tar.bz2" "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
  tar xjf "$tmp/k.tar.bz2" -C "$tmp"
  d="$tmp/kokoro-int8-multi-lang-v1_0"
  cp "$d/model.int8.onnx" "$d/voices.bin" "$d/tokens.txt" "$d/lexicon-us-en.txt" "$d/LICENSE" "$OUT/"
  # espeak-ng data: keep only what English needs (phoneme tables + English dictionary + language defs)
  mkdir -p "$OUT/espeak-ng-data"
  (cd "$d/espeak-ng-data" && cp -r phondata phondata-manifest phonindex phontab intonations en_dict lang voices "$OLDPWD/$OUT/espeak-ng-data/" 2>/dev/null || true)
  rm -rf "$tmp"
fi
du -sh "$AAR" "$OUT"
