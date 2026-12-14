#!/usr/bin/env bash
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
out="${1:-$repo/target/orlo-app}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
stage="$(mktemp -d "$out/.orlo-preview.XXXXXX")"
trap 'rm -rf "$stage"' EXIT

logo="$repo/branding/orlo.png"
[[ -s "$logo" ]]
case "$(uname -m)" in
  arm64) ;;
  *) printf 'Orlo macOS preview requires an Apple Silicon runner.\n' >&2; exit 1 ;;
esac

ORLO_PREVIEW=1 bash "$repo/scripts/build-gpui-macos.sh" \
  --release --strict-engine --arch arm64 --brand release --out "$stage"
app="$stage/Orlo.app"
mv "$stage/Ardia.app" "$app"
contents="$app/Contents"
plist="$contents/Info.plist"
bundle_id="io.github.lorenzocamporesi.orlo"

plutil -replace CFBundleName -string Orlo "$plist"
plutil -replace CFBundleDisplayName -string Orlo "$plist"
plutil -replace CFBundleIdentifier -string "$bundle_id" "$plist"
plutil -replace NSAppleEventsUsageDescription -string \
  "Orlo asks Dia for its profiles, open tabs and pinned tabs when you import them. It only reads them and changes nothing in Dia." "$plist"
plutil -replace NSLocalNetworkUsageDescription -string \
  "Orlo finds Cast devices on your network so you can cast tabs to them." "$plist"
plutil -replace NSCalendarsFullAccessUsageDescription -string \
  "Orlo shows upcoming meetings on pinned calendar tabs, alerts you before they start, and groups the tabs you open during a call." "$plist"
plutil -replace ACReleaseNotesURL -string \
  "https://github.com/LorenzoCamporesi/ardia/blob/alpha/docs/orlo-alpha.md" "$plist"
for key in CFBundleIconName ACFeedbackEmail ACFeedbackURL ACVideoTourURL SUFeedURL SUPublicEDKey SUAutomaticallyUpdate SUEnableAutomaticChecks SUScheduledCheckInterval; do
  if plutil -extract "$key" raw "$plist" >/dev/null 2>&1; then
    plutil -remove "$key" "$plist"
  fi
done
plutil -replace CFBundleIconFile -string AppIcon "$plist"

iconset="$stage/Orlo.iconset"
mkdir -p "$iconset"
for size in 16 32 128 256 512; do
  sips -z "$size" "$size" "$logo" --out "$iconset/icon_${size}x${size}.png" >/dev/null
  double=$((size * 2))
  sips -z "$double" "$double" "$logo" --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done
rm -f "$contents/Resources/Assets.car"
iconutil -c icns "$iconset" -o "$contents/Resources/AppIcon.icns"
cp "$repo/LICENSE" "$repo/LICENSE.Apache-2.0" "$repo/NOTICE" "$contents/Resources/"
codesign --force --sign - --entitlements "$repo/crates/ardia-app/resources/Ardia.entitlements" "$app"
plutil -lint "$plist"
codesign --verify --deep --strict "$app"
[[ "$(plutil -extract CFBundleIdentifier raw "$plist")" == "$bundle_id" ]]
[[ "$(plutil -extract CFBundleDisplayName raw "$plist")" == Orlo ]]
if plutil -extract SUFeedURL raw "$plist" >/dev/null 2>&1 || plutil -extract ACFeedbackURL raw "$plist" >/dev/null 2>&1; then
  printf 'The preview must not contain an upstream update or feedback endpoint.\n' >&2
  exit 1
fi
[[ -s "$contents/Resources/AppIcon.icns" && -x "$contents/MacOS/ardia" ]]
[[ -d "$contents/Frameworks/Chromium Framework.framework" ]]
if [[ -e "$out/Orlo.app" ]]; then
  printf 'Output already exists: %s/Orlo.app. Choose an empty output folder.\n' "$out" >&2
  exit 1
fi
mv "$app" "$out/Orlo.app"
printf 'Ready: %s/Orlo.app\n' "$out"
