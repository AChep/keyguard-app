// The art of the toolbar's state icons (./toolbarIcons.ts): the logo of
// ./logo.ts, recolored, with a mark in place of the keyhole.
// scripts/render-icons.ts renders it. Only the script and the tests import this
// module, so the extension doesn't bundle the art; the imports name their file
// extensions, for Node to run the script.
import {
  LOGO_BODY,
  LOGO_BODY_OUTLINE,
  LOGO_GRADIENT_STOPS,
  LOGO_PATH_COLORS,
  LOGO_PATHS,
  LOGO_SHACKLE,
  LOGO_SHACKLE_OUTLINE,
} from "./logo.ts";
import type { ToolbarIcon } from "./toolbarIcons.ts";

/**
 * The art of an icon, in the units of LOGO_TILE: the tile's gradient, as
 * LOGO_GRADIENT_STOPS, and even-odd [path data, fill] paths over the tile, in
 * paint order.
 */
export interface ToolbarIconArt {
  readonly gradient: readonly (readonly [offset: number, color: string])[];
  readonly paths: readonly (readonly [d: string, fill: string])[];
}

/** The logo, as art: the extension's icons, and the locked icon. */
export const LOGO_ART: ToolbarIconArt = {
  gradient: LOGO_GRADIENT_STOPS,
  paths: LOGO_PATHS.map((d, index) => [d, LOGO_PATH_COLORS[index]!]),
};

// The marks in place of the keyhole, on the pixel grid of the 32 px icon. The
// minus fills whole pixels of the 16 px one too: one row of four.
const MINUS = "M46.375,61.625L62.625,61.625L62.625,65.6875L46.375,65.6875Z";
const PLUS =
  "M50.4375,55.53125L58.5625,55.53125L58.5625,61.625L64.65625,61.625L64.65625,67.71875L58.5625,67.71875L58.5625,73.8125L50.4375,73.8125L50.4375,67.71875L44.34375,67.71875L44.34375,61.625L50.4375,61.625Z";
const EXCLAMATION =
  "M50.4375,55.53125L58.5625,55.53125L58.5625,65.6875L50.4375,65.6875Z" +
  "M50.4375,69.75L58.5625,69.75L58.5625,73.8125L50.4375,73.8125Z";
const CROSS =
  "M44.34375,57.5625L48.40625,55.53125L54.5,60.609375L60.59375,55.53125L64.65625,57.5625L58.5625,63.65625L64.65625,69.75L60.59375,71.78125L54.5,66.703125L48.40625,71.78125L44.34375,69.75L50.4375,63.65625Z";

/**
 * The art of each icon. Ready is the logo on green; locked is the logo, and not
 * paired the logo with a plus; off is gray, a problem amber and a security
 * issue red. The gradients keep the logo's offsets.
 */
export const TOOLBAR_ICON_ART: Record<ToolbarIcon, ToolbarIconArt> = {
  ready: {
    gradient: [
      [5, "#8BC9C1"],
      [69, "#4E9F95"],
    ],
    paths: LOGO_ART.paths,
  },
  locked: LOGO_ART,
  // A plus, to add this browser.
  not_paired: {
    gradient: LOGO_GRADIENT_STOPS,
    paths: [
      [LOGO_SHACKLE_OUTLINE, LOGO_SHACKLE],
      [LOGO_BODY_OUTLINE, LOGO_BODY],
      [PLUS, LOGO_SHACKLE],
    ],
  },
  off: {
    gradient: [
      [5, "#ABB3BB"],
      [69, "#7F8993"],
    ],
    paths: [
      [LOGO_SHACKLE_OUTLINE, "#424C56"],
      [LOGO_BODY_OUTLINE, "#C5CCD2"],
      [MINUS, "#424C56"],
    ],
  },
  problem: {
    gradient: [
      [5, "#F4BE73"],
      [69, "#D68C39"],
    ],
    paths: [
      [LOGO_SHACKLE_OUTLINE, "#422800"],
      [LOGO_BODY_OUTLINE, "#FFF0D4"],
      [EXCLAMATION, "#422800"],
    ],
  },
  security: {
    gradient: [
      [5, "#DD7477"],
      [69, "#BD4751"],
    ],
    paths: [
      [LOGO_SHACKLE_OUTLINE, "#40151A"],
      [LOGO_BODY_OUTLINE, "#FFE3E3"],
      [CROSS, "#40151A"],
    ],
  },
};
