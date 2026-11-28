#!/usr/bin/env bash
# M11 – generisanje test medija (Linux/macOS). Upotreba: tools/generate-media.sh [trajanje_s]
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew :server:generateMedia -PmediaDuration="${1:-600}"
