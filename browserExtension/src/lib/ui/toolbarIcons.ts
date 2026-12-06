// The toolbar button's icons, one for each state of the extension: the logo of
// ./logo.ts, recolored, with a mark in place of the keyhole.
// scripts/render-icons.ts renders them to public/toolbar/; the background
// shows the one of its status, see ./statusText.ts. A leaf.

/** The states, each with an icon. */
export const TOOLBAR_ICONS = ["ready", "locked", "not_paired", "off", "problem", "security"] as const;

export type ToolbarIcon = (typeof TOOLBAR_ICONS)[number];

/** The rendered sizes: the toolbar's 16 px, and 32 px on 2x screens. */
export const TOOLBAR_ICON_SIZES = [16, 32] as const;

export type ToolbarIconSize = (typeof TOOLBAR_ICON_SIZES)[number];

/**
 * The rendered files of [icon], by size, relative to the extension's root, for
 * `action.setIcon` and the manifest's `action.default_icon`.
 */
export function toolbarIconPaths(icon: ToolbarIcon): Record<ToolbarIconSize, string> {
  return { 16: `toolbar/${icon}-16.png`, 32: `toolbar/${icon}-32.png` };
}
