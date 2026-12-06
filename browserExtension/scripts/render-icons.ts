// Renders the extension's icons, public/icon/<size>.png, and their source,
// ../artwork/browser-extension-icon.svg, from the logo of src/lib/ui/logo.ts;
// and the toolbar's state icons, public/toolbar/<state>-<size>.png, and theirs,
// ../artwork/browser-extension-toolbar-<state>.svg, from the art of
// src/lib/ui/toolbarIconArt.ts. See BUILDING.md: `pnpm render:icons`.
//
// Chromium draws them, through Playwright: its own full build (`pnpm exec
// playwright install chromium`), or the Chrome or Chromium at CHROME_PATH. Its
// headless shell draws the edges differently.
import { mkdir, writeFile } from "node:fs/promises";
import path from "node:path";
import { chromium, type Page } from "@playwright/test";
import { LOGO_TILE, LOGO_TILE_RADIUS } from "../src/lib/ui/logo.ts";
import { LOGO_ART, TOOLBAR_ICON_ART, type ToolbarIconArt } from "../src/lib/ui/toolbarIconArt.ts";
import { TOOLBAR_ICON_SIZES, TOOLBAR_ICONS, toolbarIconPaths } from "../src/lib/ui/toolbarIcons.ts";

const root = path.join(import.meta.dirname, "..");

/**
 * The icons and their tiles, in pixels. The rounded tile fills the small ones;
 * the store's 128 px icon has 96 px of art in 16 px of transparent padding.
 */
const ICONS = [
  { size: 16, tile: 16 },
  { size: 32, tile: 32 },
  { size: 48, tile: 48 },
  { size: 128, tile: 96 },
] as const;

/** [art] on its tile, with [tile] of [size] pixels for the tile. */
function svg(art: ToolbarIconArt, size: number, tile: number): string {
  const { x, y, size: units } = LOGO_TILE;
  const margin = ((size - tile) / 2) * (units / tile);
  const viewBox = [x - margin, y - margin, units + 2 * margin, units + 2 * margin].join(" ");
  const stops = art.gradient.map(([offset, color]) => `<stop offset="${offset}%" stop-color="${color}"/>`);
  const paths = art.paths.map(([d, fill]) => `<path fill="${fill}" fill-rule="evenodd" d="${d}"/>`);
  return [
    `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="${viewBox}">`,
    `<defs><linearGradient id="tile" x1="0" y1="0" x2="0" y2="1">${stops.join("")}</linearGradient></defs>`,
    `<rect x="${x}" y="${y}" width="${units}" height="${units}" rx="${units * LOGO_TILE_RADIUS}" fill="url(#tile)"/>`,
    ...paths,
    "</svg>",
    "",
  ].join("\n");
}

/** Draws [markup], an SVG, to [file], relative to the extension's directory, on a transparent background. */
async function render(page: Page, markup: string, file: string) {
  await page.setContent(`<body style="margin: 0">${markup}</body>`);
  await page.locator("svg").screenshot({ path: path.join(root, file), omitBackground: true });
  console.log(file);
}

await writeFile(path.join(root, "../artwork/browser-extension-icon.svg"), svg(LOGO_ART, 128, 128));
for (const icon of TOOLBAR_ICONS) {
  await writeFile(
    path.join(root, `../artwork/browser-extension-toolbar-${icon}.svg`),
    svg(TOOLBAR_ICON_ART[icon], 128, 128),
  );
}
await mkdir(path.join(root, "public/toolbar"), { recursive: true });

const browser = await chromium.launch({ channel: "chromium", executablePath: process.env.CHROME_PATH || undefined });
try {
  const page = await browser.newPage({ deviceScaleFactor: 1 });
  for (const { size, tile } of ICONS) {
    await render(page, svg(LOGO_ART, size, tile), `public/icon/${size}.png`);
  }
  // The toolbar's icons fill their tiles, as the small icons above.
  for (const icon of TOOLBAR_ICONS) {
    for (const size of TOOLBAR_ICON_SIZES) {
      await render(page, svg(TOOLBAR_ICON_ART[icon], size, size), `public/${toolbarIconPaths(icon)[size]}`);
    }
  }
} finally {
  await browser.close();
}
