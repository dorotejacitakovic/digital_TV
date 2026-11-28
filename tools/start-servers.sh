#!/usr/bin/env bash
# M11 – pokretanje servera (Linux/macOS). Upotreba: tools/start-servers.sh [public_host]
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f media/channels.properties ] || { echo "Nema medija – pokrenite tools/generate-media.sh"; exit 1; }
./gradlew -q :server:installDist
mkdir -p logs
log="logs/servers_$(date +%Y%m%d_%H%M%S).log"
echo "Log: $log (Ctrl+C za kraj)"
server/build/install/m11-server/bin/m11-server --media "$PWD/media" --public-host "${1:-10.0.2.2}" 2>&1 | tee "$log"
