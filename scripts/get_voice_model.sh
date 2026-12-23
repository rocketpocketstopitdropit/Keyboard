#!/usr/bin/env bash
# Downloads what voice typing needs (too big for the repo) and puts it in the
# app: the sherpa-onnx library, the voice detector, the English speech model and
# the punctuation model.
# Every file is checked against a known SHA-256.
set -euo pipefail
cd "$(dirname "$0")/.."
BASE=https://github.com/k2-fsa/sherpa-onnx/releases/download
MODEL=sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8
CACHE=.voice-cache
OUT=app/src/main/assets/voice
mkdir -p "$CACHE" "$OUT" app/libs

fetch() { # name url sha256
  if ! echo "$3  $CACHE/$1" | sha256sum -c --status 2>/dev/null; then
    curl -fsSL --retry 5 --retry-all-errors -o "$CACHE/$1" "$2"
    echo "$3  $CACHE/$1" | sha256sum -c
  fi
}
fetch sherpa-onnx.aar "$BASE/v2.0.4/sherpa-onnx-2.0.4.aar" 1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc
fetch silero_vad.onnx "$BASE/asr-models/silero_vad.onnx" 9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6
fetch model.tar.bz2 "$BASE/asr-models/$MODEL.tar.bz2" f628312e9fdf8686374cb01a69425c41732529d540860311f16f37cbc32cfe9b

PUNCT=sherpa-onnx-online-punct-en-2024-08-06
fetch punct.tar.bz2 "$BASE/punctuation-models/$PUNCT.tar.bz2" 9f5e5a72c7d2829635bd074fce92b6bbd5b78da8a52e7ad8ed1be933f366b99d

cp "$CACHE/sherpa-onnx.aar" app/libs/
cp "$CACHE/silero_vad.onnx" "$OUT/"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
tar xjf "$CACHE/model.tar.bz2" -C "$TMP"
for f in encoder.int8.onnx decoder.int8.onnx joiner.int8.onnx tokens.txt; do
  cp "$TMP/$MODEL/$f" "$OUT/"
done
tar xjf "$CACHE/punct.tar.bz2" -C "$TMP"
cp "$TMP/$PUNCT/model.int8.onnx" "$OUT/punct.int8.onnx"
cp "$TMP/$PUNCT/bpe.vocab" "$OUT/punct_bpe.vocab"
ls -l "$OUT" app/libs
