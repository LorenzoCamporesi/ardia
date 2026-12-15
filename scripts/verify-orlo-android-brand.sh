#!/usr/bin/env bash
set -euo pipefail

aapt2="${1:?Pass the aapt2 executable}"
apk="${2:?Pass the Volta APK}"
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
canonical="$repo/apps/android/app/src/main/res/drawable-nodpi/orlo_logo.webp"

resources="$("$aapt2" dump resources "$apk")"
if grep -E 'resource [[:xdigit:]x]+ (drawable/(start_app_icon|ardia_logo(_plain)?|ic_launcher_foreground|ic_launcher_monochrome)|mipmap/ic_launcher(_round)?)$' <<<"$resources"; then
    echo "An upstream Ardia logo is still packaged in the Volta APK." >&2
    exit 1
fi

badging="$("$aapt2" dump badging "$apk")"
grep -Fxq "application-label:'Volta'" <<<"$badging"
grep -Eq "^application-icon-[0-9]+:'res/mipmap-anydpi-v26/orlo_launcher.xml'$" <<<"$badging"
unzip -p "$apk" 'res/drawable-nodpi*/orlo_logo.webp' | cmp - "$canonical"
