#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

mkdir -p docs
cp llms.txt docs/llms.txt

CORE_FILES=(
  "llms.txt"
  "docs/llm/android-deployment.md"
  "docs/en/quickstart.md"
  "docs/en/provisioning.md"
  "docs/en/routing-and-dns.md"
  "docs/en/tools-and-sync.md"
  "docs/en/constructor.md"
  "docs/en/building.md"
  "docs/en/troubleshooting.md"
)

TMP_OUT="$(mktemp "${TMPDIR:-/tmp}/llms-full.XXXXXX")"
trap 'rm -f "$TMP_OUT"' EXIT

for rel in "${CORE_FILES[@]}"; do
  if [ ! -f "$rel" ]; then
    echo "error: missing required file: $rel" >&2
    exit 1
  fi
  printf '=== FILE: %s ===\n\n' "$rel" >> "$TMP_OUT"
  cat "$rel" >> "$TMP_OUT"
  printf '\n\n' >> "$TMP_OUT"
done

mv "$TMP_OUT" llms-full.txt
cp llms-full.txt docs/llms-full.txt
chmod 644 "$ROOT_DIR/llms-full.txt" "$ROOT_DIR/docs/llms-full.txt" "$ROOT_DIR/docs/llms.txt"

echo "Generated docs/llms.txt, llms-full.txt, and docs/llms-full.txt:"
wc -l -c llms.txt docs/llms.txt llms-full.txt docs/llms-full.txt
