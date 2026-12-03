#!/usr/bin/env bash
# Builds the iOS app and installs it on the connected iPhone: Release by default, CONFIG=Debug for a
# quick dev build (Kotlin/Native's optimized Release link takes ~4 min, Debug's ~10 s, but Debug
# runs noticeably slower on the phone). Uses Xcode 26, since Xcode 27 can't deploy to iOS 15 (the
# iPhone 7). TEAM is your Personal Team id (Xcode > Settings > Accounts), kept out of git; by
# default it's read from the free team Xcode is signed in with. A free team can only sign bundle ids
# it already has a profile for on the device, so BUNDLE_ID can override the real one.
#   [CONFIG=Debug] [TEAM=XXXXXXXXXX] [BUNDLE_ID=...] ./install-device.sh
set -euo pipefail
cd "$(dirname "$0")"
CONFIG=${CONFIG:-Release}
TEAM=${TEAM:-$(defaults read com.apple.dt.Xcode IDEProvisioningTeamByIdentifier 2>/dev/null |
  awk '/isFreeProvisioningTeam = 1/ { free = 1 } free && /teamID =/ { gsub(/[ ;]/, "", $3); print $3; exit }')}
: "${TEAM:?set TEAM to your Personal Team id (none found among the Xcode accounts)}"
# Fail before the minutes-long build, not after it.
[ -n "$(idevice_id -l)" ] || { echo "No iPhone connected (over USB)." >&2; exit 1; }
[ -d Feltbok.xcodeproj ] || xcodegen
DEVELOPER_DIR=${DEVELOPER_DIR:-/Applications/Xcode-26.app/Contents/Developer} xcodebuild \
  -project Feltbok.xcodeproj -scheme Feltbok -configuration "$CONFIG" -destination 'generic/platform=iOS' \
  -derivedDataPath ../build/ios-device DEVELOPMENT_TEAM="$TEAM" \
  PRODUCT_BUNDLE_IDENTIFIER="${BUNDLE_ID:-io.github.mortenfyhn.feltbok}" build 2>&1 |
  grep -E 'error:|BUILD (SUCCEEDED|FAILED)'
ideviceinstaller install ../build/ios-device/Build/Products/"$CONFIG"-iphoneos/Feltbok.app 2>&1 |
  grep -E 'ERROR|Complete'
