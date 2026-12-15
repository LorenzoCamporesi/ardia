#!/usr/bin/env bash
set -euo pipefail

repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
[[ "$(uname -s)-$(uname -m)" == Linux-x86_64 ]]
cd "$repo"
out=${1:-"$repo/target/orlo-linux"}
mkdir -p -- "$out"
out=$(cd -- "$out" && pwd)
stage=$(mktemp -d -- "$out/.stage.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT

export ORLO_PREVIEW=1
export ARDIACORE_PREBUILT_REPO=ardia-browser/ardia
export ARDIACORE_PREBUILT_LINUX_TABLE="$repo/scripts/linux/orlo-engine-x64.tsv"
export ARDIACORE_PREBUILT_TABLE_URL=none
unset ARDIACORE_PREBUILT_ASSETS

if ! awk -F '\t' -v key="$(engine/engine-key.sh --platform linux)" '$1 == key { found = 1 } END { exit !found }' "$ARDIACORE_PREBUILT_LINUX_TABLE"; then
  printf 'No pinned Linux x64 engine matches this checkout. Verify and update the pin before building.\n' >&2
  exit 1
fi

engine_dir=$(scripts/linux/fetch-engine.sh --cpu x64)
app_lib=$(scripts/linux/build-gpui.sh app-lib --cpu x64)
version=$(sed -n 's/^ARDIA_VERSION=//p' "$repo/version.env")
test -n "$version"
args=(--out "$engine_dir" --app-lib "$app_lib" --version "$version" --stage-only "$stage/Volta")
if [[ -n "${ORLO_UBO_DIR:-}" ]]; then
  args+=(--content-blocker "$ORLO_UBO_DIR")
fi
python3 scripts/linux/package.py "${args[@]}"

runtime="$stage/Volta/lib/ardia"
rm -rf -- "$stage/Volta/bin" "$stage/Volta/share" "$stage/Volta/install.sh"
rm -f -- "$runtime/ardia-update" "$runtime/ardia-update-verify" "$runtime/linux-update.pem"
install -m 755 scripts/linux/orlo-launch "$stage/Volta/Volta"
install -m 644 branding/orlo.png "$stage/Volta/Volta.png"
install -m 644 LICENSE LICENSE.Apache-2.0 NOTICE docs/orlo-desktop-previews.md "$stage/Volta/"
test -x "$runtime/ardia"
test -x "$runtime/libardia_app.so"
test -s "$stage/Volta/Volta.png"
readelf -h "$runtime/ardia" | grep -q '^  Machine:.*Advanced Micro Devices X86-64'
readelf -h "$runtime/libardia_app.so" | grep -q '^  Machine:.*Advanced Micro Devices X86-64'
tar -C "$stage" -cf - Volta | xz -T2 -1 > "$stage/Volta-linux-x64.tar.xz"
mv -- "$stage/Volta-linux-x64.tar.xz" "$out/"
cd "$out"
sha256sum Volta-linux-x64.tar.xz > Volta-linux-x64.tar.xz.sha256
