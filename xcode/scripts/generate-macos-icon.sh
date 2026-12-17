#!/bin/sh
# Refresh the native Icon Composer layers and the JVM app's standalone ICNS.
# The ICNS rendering depends on Xcode. The current export uses Xcode 27.0 (27A266a).
set -eu
cd "$(dirname "$0")/../.."

output="$(mktemp -d)"
trap 'rm -rf "$output"' EXIT
target="$(awk '/^MACOSX_DEPLOYMENT_TARGET = / { print $3 }' xcode/DeploymentTargets.xcconfig)"
: "${target:?Missing MACOSX_DEPLOYMENT_TARGET in xcode/DeploymentTargets.xcconfig}"

# Compile a temporary copy before updating either app.
icon=macosApp/macosApp/AppIcon.icon
cp -R "$icon" "$output/AppIcon.icon"
python3 scripts/export_keyguard_logo.py --macos "$output/AppIcon.icon"
xcrun actool "$output/AppIcon.icon" \
    --platform macosx --minimum-deployment-target "$target" \
    --app-icon AppIcon --standalone-icon-behavior all \
    --output-partial-info-plist "$output/Info.plist" \
    --compile "$output"
cp "$output/AppIcon.icon/icon.json" "$icon/"
cp "$output/AppIcon.icon/Assets/"*.svg "$icon/Assets/"
cp "$output/AppIcon.icns" desktopApp/icon.icns
