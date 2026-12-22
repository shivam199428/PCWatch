#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AGENT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
OUT_DIR="$AGENT_ROOT/build/linux-packages"
mkdir -p "$OUT_DIR"

NFPM_BIN="${NFPM_BIN:-$HOME/go/bin/nfpm}"
GO_BIN="${GO_BIN:-/usr/local/go/bin/go}"

cd "$AGENT_ROOT"
GOOS=linux GOARCH=amd64 "$GO_BIN" build -trimpath -ldflags="-s -w" -o "$AGENT_ROOT/build/linux-amd64/pcwatch-agent" ./cmd/pcwatch-agent
GOOS=linux GOARCH=arm64 "$GO_BIN" build -trimpath -ldflags="-s -w" -o "$AGENT_ROOT/build/linux-arm64/pcwatch-agent" ./cmd/pcwatch-agent

cd "$SCRIPT_DIR"
chmod +x ./scripts/*.sh

for arch in amd64 arm64; do
  PCWATCH_BIN="$AGENT_ROOT/build/linux-$arch/pcwatch-agent"
  TMP_CFG="$(mktemp)"
  sed -e "s|\${PCWATCH_ARCH}|$arch|g" -e "s|\${PCWATCH_BIN}|$PCWATCH_BIN|g" ./nfpm.yaml > "$TMP_CFG"
  "$NFPM_BIN" package --packager deb --config "$TMP_CFG" --target "$OUT_DIR/"
  "$NFPM_BIN" package --packager rpm --config "$TMP_CFG" --target "$OUT_DIR/"
  rm -f "$TMP_CFG"
done

ls -lh "$OUT_DIR"
sha256sum "$OUT_DIR"/* > "$OUT_DIR/SHA256SUMS"
cat "$OUT_DIR/SHA256SUMS"
