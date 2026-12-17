"""Export the shared lock artwork for Icon Composer or a square website image."""

import argparse
import json
from pathlib import Path
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
SVG = "{http://www.w3.org/2000/svg}"
ET.register_namespace("", SVG[1:-1])
ET.register_namespace("xlink", "http://www.w3.org/1999/xlink")


def export_web(art):
    # Keep the lock's position and lighting, replacing the macOS tile and shadow.
    art.set("viewBox", "100 100 824 824")
    background = art.find("./*[@id='Background']")
    background.clear()
    ET.SubElement(
        background, SVG + "rect", x="100", y="100", width="824", height="824", fill="url(#blue)"
    )
    print(ET.tostring(art, encoding="unicode"))


def composer_color(stop):
    rgb = bytes.fromhex(stop.attrib["stop-color"].removeprefix("#"))
    return "extended-srgb:" + ",".join(f"{c / 255:.5f}" for c in rgb) + ",1.00000"


def export_macos(art, icon):
    # Icon Composer supplies the tile, shadows and highlights. Each layer needs
    # only its own filled shapes and gradients, in the original 1024-unit grid.
    for name, fills in [
        ("Shackle", ("graphite", "reflection")),
        ("Keyhole", ("ink",)),
        ("Body", ("porcelain", "edge")),
    ]:
        layer = ET.Element(SVG + "svg", art.attrib)
        layer.append(ET.Comment(" Generated from artwork/keyguard-macos.svg. Edit the master SVG. "))
        defs = ET.SubElement(layer, SVG + "defs")
        for fill in fills:
            gradient = art.find(f".//*[@id='{fill}']")
            if fill == "edge":
                # Compensate for the brighter rim applied by Icon Composer.
                stop = gradient[1]
                opacity = float(stop.attrib["stop-opacity"])
                stop.set("stop-opacity", f"{min(1, opacity * 1.4):.3g}")
            defs.append(gradient)
            if fill == "porcelain":
                # The standalone SVG reuses this outline for its shadow and bevel.
                outline = art.find(".//*[@id='lock']")
                ET.SubElement(layer, SVG + "path", {
                    "fill": "url(#porcelain)",
                    "fill-rule": outline.attrib["fill-rule"],
                    "d": " ".join(outline.attrib["d"].split()),
                })
            else:
                layer.append(art.find(f".//*[@id='{name}']/*[@fill='url(#{fill})']"))
        ET.indent(layer)
        (icon / "Assets" / f"{name}.svg").write_text(ET.tostring(layer, encoding="unicode") + "\n")

    # Preserve the platform-specific appearance overrides and group settings.
    manifest = icon / "icon.json"
    config = json.loads(manifest.read_text())
    config["fill"]["linear-gradient"] = [
        composer_color(stop) for stop in art.find(".//*[@id='blue']")
    ]
    manifest.write_text(json.dumps(config, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--web", action="store_true", help="Print the square SVG")
    target.add_argument("--macos", type=Path, metavar="ICON", help="Update an Icon Composer package")
    args = parser.parse_args()
    artwork = ET.parse(ROOT / "artwork/keyguard-macos.svg").getroot()
    if args.web:
        export_web(artwork)
    else:
        export_macos(artwork, args.macos)
