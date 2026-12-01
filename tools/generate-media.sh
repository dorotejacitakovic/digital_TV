#!/usr/bin/env bash
# M11 – generisanje medija (Linux/macOS).
#   tools/generate-media.sh --videos ~/Desktop/videi   kanali iz stvarnih videa (tools/emisije.properties)
#   tools/generate-media.sh [trajanje_s]               sintetički test mediji (podrazumevano 600 s)
set -euo pipefail
cd "$(dirname "$0")/.."
if [ "${1:-}" = "--videos" ]; then
    ./gradlew :server:generateMedia -PvideoDir="$(cd "${2:?folder sa videima}" && pwd)"
else
    ./gradlew :server:generateMedia -PmediaDuration="${1:-600}"
fi
