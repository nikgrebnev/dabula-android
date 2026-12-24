#!/usr/bin/env bash
set -euo pipefail

# Build and copy dabula.aar from the companion Go mobile module into app/libs/dabula.aar.
# Usage:
#   scripts/sync-aar.sh
#   NEBULA_DIR=/path/to/nebula scripts/sync-aar.sh

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
NEBULA_DIR="${NEBULA_DIR:-${REPO_ROOT}/../nebula-upstream-work}"
BUILD_SCRIPT="${NEBULA_DIR}/mobile/build-aar.sh"
OUT_AAR="${REPO_ROOT}/app/libs/dabula.aar"

if [[ ! -x "${BUILD_SCRIPT}" ]]; then
  echo "Missing mobile build script: ${BUILD_SCRIPT}" >&2
  echo "Set NEBULA_DIR=/path/to/nebula-repo and retry." >&2
  exit 1
fi

exec "${BUILD_SCRIPT}" --out "${OUT_AAR}" "$@"
