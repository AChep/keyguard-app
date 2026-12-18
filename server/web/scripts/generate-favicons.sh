#!/bin/sh
# Requires Python 3, librsvg (rsvg-convert) and ImageMagick 7 (magick).
set -eu
cd "$(dirname "$0")/.."

output="$(mktemp -d)"
trap 'rm -rf "$output"' EXIT

# The 16px drawing has a wider keyhole and shackle for the smallest tabs.
rsvg-convert -w 16 ../../artwork/keyguard-favicon-16.svg -o "$output/favicon-16x16.png"
rsvg-convert -w 32 ../../artwork/keyguard-favicon.svg -o "$output/favicon-32x32.png"
rsvg-convert -w 48 ../../artwork/keyguard-favicon.svg -o "$output/favicon-48x48.png"
magick "$output/favicon-16x16.png" "$output/favicon-32x32.png" "$output/favicon-48x48.png" "$output/favicon.ico"

# CSS and iOS round the corners. Render the full square at twice its design size.
python3 ../../scripts/export_keyguard_logo.py --web > "$output/web.svg"
rsvg-convert -w 1648 "$output/web.svg" -o "$output/web.png"
magick "$output/web.png" -resize 256x256 -strip "PNG24:$output/logo.png"
magick "$output/web.png" -resize 180x180 -strip "PNG24:$output/apple-touch-icon.png"
# Google Play's 512px store icon; the store applies its own mask.
magick "$output/web.png" -resize 512x512 -strip "PNG24:$output/ic_launcher_web.png"

cp "$output/favicon-16x16.png" "$output/favicon-32x32.png" "$output/favicon.ico" "$output/apple-touch-icon.png" public/
cp "$output/logo.png" src/assets/
cp "$output/ic_launcher_web.png" ../../artwork/
