#!/usr/bin/env bash
# Offline check of the XPAN「放宽真 50MP」four-threshold edit. Compiles the real decision_cond.cpp
# and xpan_limits.h, applies the edit to the real lafa decision config, then verifies:
#   * only HQRAW's XPAN entry branch and plan[6] condition moved (every other node/plan byte-equal)
#   * XPAN dark with relaxed values -> HQRAW plan[6] 60/35; stock defaults -> NIGHT 63/28
#   * 哈苏超清 through HQRAW keeps the stock result with the same config
#   tools/xpan_limits_test/run.sh [decision-config.plain]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
cpp="$root/lafa-port/app/src/main/cpp"
stub="$root/tools/hqraw_patch_test/stub"
cfg=${1:-$root/artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

g++ -std=c++17 -O1 -Wall -Wextra -I "$stub" -I "$cpp" \
    -c "$cpp/decision_cond.cpp" -o "$tmp/decision_cond.o"
g++ -std=c++17 -O1 -Wall -Wextra -I "$stub" -I "$cpp" \
    "$here/main.cpp" "$tmp/decision_cond.o" -o "$tmp/limits_test"
"$tmp/limits_test" "$cfg" "$tmp/relaxed.json" "$tmp/defaults.json"
python3 "$here/verify.py" "$cfg" "$tmp/relaxed.json" "$tmp/defaults.json"
