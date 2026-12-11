#!/usr/bin/env bash
# Offline check of the 强制真 50MP decision-config patch (no device needed).
#   tools/hqraw_patch_test/run.sh [decision-config.plain] [other-config.plain]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
cpp="$root/lafa-port/app/src/main/cpp"
tmp=$(mktemp -d)
out=$(mktemp -d)

g++ -std=c++17 -O1 -Wall -Wextra -I "$here/stub" -I "$cpp" -Daccess=hpTestAccess \
    -DHP_GATES_PATH="\"$tmp/hp_gates\"" \
    -c "$cpp/hasselblad_tags.cpp" -o "$tmp/hasselblad_tags.o"
g++ -std=c++17 -O1 -I "$cpp" -c "$cpp/decision_cond.cpp" -o "$tmp/decision_cond.o"
g++ -std=c++17 -O1 -I "$cpp" "$here/harness.cpp" "$tmp/hasselblad_tags.o" \
    "$tmp/decision_cond.o" -o "$tmp/hqraw_test"

cfg=${1:-$root/artifacts/popframe/decrypted/lafa/oplus_camera_preview_decision_config.json.plain}
other=${2:-$root/artifacts/popframe/decrypted/lafa/oplus_camera_aps_config.json.plain}
"$tmp/hqraw_test" "$cfg" "$other" "$out" "$tmp/hp_gates"
python3 "$here/verify.py" "$cfg" "$other" "$out"
rm -rf "$tmp" "$out"
