#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
mkdir -p "$ROOT_DIR/app/libs" "$ROOT_DIR/third_party"

if [ ! -f "$ROOT_DIR/app/libs/sherpa-onnx-2.0.4.aar" ]; then
  echo "Downloading sherpa-onnx-2.0.4.aar..."
  curl -fsSL \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar" \
    -o "$ROOT_DIR/app/libs/sherpa-onnx-2.0.4.aar"
fi

if [ ! -d "$ROOT_DIR/third_party/llama.cpp/.git" ]; then
  echo "Cloning llama.cpp (b13760)..."
  git clone --depth 1 --branch b13760 https://github.com/ggml-org/llama.cpp.git "$ROOT_DIR/third_party/llama.cpp"
fi

echo "Dependencies ready."
