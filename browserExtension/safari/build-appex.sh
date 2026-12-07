#!/bin/sh
# Builds the Safari app extension, KeyguardSafari.appex, around the web extension
# and signs it. desktopApp/build.gradle.kts runs it on
# macOS, and embeds the result in Keyguard.app/Contents/PlugIns.
#
#   build-appex.sh [--host-bundle-id <id>] [--version <version>] [--web-extension <dir>]
#                  <output dir> [<signing identity>]
#
# --host-bundle-id  the bundle ID of the app that embeds the appex, which is
#                   `<id>.safari`. Default: com.artemchep.keyguard.
# --version         CFBundleShortVersionString and CFBundleVersion.
#                   Default: MARKETING_VERSION of xcode/Version.xcconfig.
# --web-extension   the WXT output to package. Default: ../.output/safari-mv3,
#                   which `pnpm build:safari` writes; a development build is
#                   in ../.output/safari-mv3-dev.
# identity          a codesign identity. Without one the appex is signed ad hoc,
#                   which Safari loads only with "Allow unsigned extensions".
#
# Build the web extension first: `pnpm build:safari` in browserExtension/.
set -eu

usage() {
    echo "usage: $0 [--host-bundle-id <id>] [--version <version>] [--web-extension <dir>] <output dir> [<signing identity>]" >&2
    exit 2
}

SAFARI_DIR=$(cd "$(dirname "$0")" && pwd)
HOST_BUNDLE_ID=com.artemchep.keyguard
VERSION=
WEB_EXTENSION=$SAFARI_DIR/../.output/safari-mv3
while [ $# -gt 0 ]; do
    case "$1" in
        --host-bundle-id) [ $# -ge 2 ] || usage; HOST_BUNDLE_ID=$2; shift 2 ;;
        --version) [ $# -ge 2 ] || usage; VERSION=$2; shift 2 ;;
        --web-extension) [ $# -ge 2 ] || usage; WEB_EXTENSION=$2; shift 2 ;;
        --) shift; break ;;
        -*) usage ;;
        *) break ;;
    esac
done
[ $# -ge 1 ] && [ $# -le 2 ] || usage
OUT_DIR=$1
IDENTITY=${2:--}

if ! command -v xcodegen >/dev/null 2>&1; then
    echo "error: XcodeGen is not installed. Install it with: brew install xcodegen" >&2
    exit 1
fi
if [ ! -f "$WEB_EXTENSION/manifest.json" ]; then
    echo "error: $WEB_EXTENSION has no manifest.json. Run: cd browserExtension && pnpm build:safari" >&2
    exit 1
fi
# Absolute: Xcode's copy phase runs in another directory.
WEB_EXTENSION=$(cd "$WEB_EXTENSION" && pwd)

WORK=$(mktemp -d "${TMPDIR:-/tmp}/keyguard-safari.XXXXXX")
trap 'rm -rf "$WORK"' EXIT

xcodegen generate --quiet --spec "$SAFARI_DIR/project.yml"
# The version of xcode/Version.xcconfig, unless --version overrides it.
set --
[ -z "$VERSION" ] || set -- MARKETING_VERSION="$VERSION"
# Unsigned: Xcode would sign with the project's settings, codesign below signs
# with the caller's identity instead.
xcodebuild -quiet \
    -project "$SAFARI_DIR/KeyguardSafari.xcodeproj" \
    -target KeyguardSafari \
    -configuration Release \
    SYMROOT="$WORK/build" \
    OBJROOT="$WORK/obj" \
    KEYGUARD_SAFARI_HOST_BUNDLE_ID="$HOST_BUNDLE_ID" \
    KEYGUARD_SAFARI_WEB_EXTENSION="$WEB_EXTENSION" \
    CODE_SIGNING_ALLOWED=NO \
    "$@" \
    build
APPEX="$WORK/build/Release/KeyguardSafari.appex"

# Hardened runtime and a secure timestamp are notarization requirements. An ad
# hoc signature can't have a timestamp.
if [ "$IDENTITY" = "-" ]; then
    TIMESTAMP=--timestamp=none
else
    TIMESTAMP=--timestamp
fi
codesign --force --options runtime "$TIMESTAMP" \
    --entitlements "$SAFARI_DIR/KeyguardSafari/KeyguardSafari.entitlements" \
    --sign "$IDENTITY" "$APPEX"
codesign --verify --strict "$APPEX"

mkdir -p "$OUT_DIR"
rm -rf "$OUT_DIR/KeyguardSafari.appex"
ditto "$APPEX" "$OUT_DIR/KeyguardSafari.appex"
echo "$OUT_DIR/KeyguardSafari.appex"
