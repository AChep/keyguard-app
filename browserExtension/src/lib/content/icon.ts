import { mapPoint, type MenuBox } from "../page/geometry";

const MIN_ICON_SIZE = 16;
const MAX_ICON_SIZE = 24;
const GAP = 4;
const INSET = 6;
const MIN_TEXT_WIDTH = 70;

/** Keep the icon opposite the text, clear of space reserved for controls such as a password reveal button. */
export function iconMetrics(style: CSSStyleDeclaration): NonNullable<MenuBox["icon"]> {
  const rtl = style.direction === "rtl";
  const align = style.textAlign;
  const left = align === "right" || (align === "end" ? !rtl : align !== "left" && rtl);
  const padding = Number.parseFloat(left ? style.paddingLeft : style.paddingRight) || 0;
  return { left, inset: Math.max(INSET, padding) };
}

/** Measure only the detected digits on this row. Keep the actual field box for visibility and focus checks. */
export function digitBounds(field: HTMLInputElement, rect: MenuBox, group: readonly HTMLInputElement[]) {
  let left = rect.left;
  const end = rect.left + rect.width;
  let right = end;
  const middle = rect.top + rect.height / 2;
  for (const digit of group) {
    if (digit === field || !digit.isConnected) continue;
    const box = digit.getBoundingClientRect();
    if (box.width <= 0 || box.top > middle || box.bottom <= middle) continue;
    left = Math.min(left, box.left);
    right = Math.max(right, box.right);
  }
  return left < rect.left || right > end ? { before: rect.left - left, after: right - end } : undefined;
}

/** The group controls horizontal placement only. All viewport checks still use the focused digit. */
export function rowEdges(field: MenuBox) {
  return {
    start: field.left - (field.group?.before ?? 0),
    end: field.left + field.width + (field.group?.after ?? 0),
  };
}

/** Bound the field only after all frame transforms have been composed. The menu
 * stays upright. Digit groups extend along the field's original horizontal axis. */
export function fieldBounds(field: MenuBox): MenuBox {
  const m = field.axes;
  if (!m) return field;
  const center = mapPoint(field, field.width / 2, field.height / 2);
  const width = Math.abs(m.a) * field.width + Math.abs(m.c) * field.height;
  const height = Math.abs(m.b) * field.width + Math.abs(m.d) * field.height;
  const box: MenuBox = { left: center.x - width / 2, top: center.y - height / 2, width, height };
  if (field.icon)
    box.icon = { ...field.icon, left: field.icon.left !== m.a < 0, inset: field.icon.inset * Math.abs(m.a) };
  if (field.group) {
    const { before, after } = field.group;
    box.group = {
      before: Math.abs(m.a) * (m.a < 0 ? after : before),
      after: Math.abs(m.a) * (m.a < 0 ? before : after),
    };
    box.top -= Math.abs(m.b) * (m.b < 0 ? after : before);
    box.height += Math.abs(m.b) * (before + after);
  }
  return box;
}

const iconSize = (height: number) => Math.min(MAX_ICON_SIZE, Math.max(MIN_ICON_SIZE, Math.round(height * 0.625)));

/** Place the upright icon along the field's center line, not in an empty corner
 * of its rotated bounding box. Keep the usual placement for axis-aligned fields. */
function angledIcon(field: MenuBox, viewport: MenuBox) {
  const { a, b, c, d } = field.axes!;
  const along = Math.hypot(a, b);
  const height = (field.height * Math.abs(a * d - b * c)) / along;
  const size = iconSize(height);
  const left = field.icon?.left;
  const inset = Math.max(INSET, (field.icon?.inset ?? INSET) * along);
  const inside = !field.group && field.width * along >= MIN_TEXT_WIDTH + inset + size;
  const offset = (inside ? inset + size / 2 : -GAP - size / 2) / along;
  const start = offset - (field.group?.before ?? 0);
  const end = field.width - offset + (field.group?.after ?? 0);
  for (const x of left ? [start, end] : [end, start]) {
    const point = mapPoint(field, x, field.height / 2);
    const tile = { size, left: Math.round(point.x - size / 2), top: Math.round(point.y - size / 2) };
    if (
      tile.left >= viewport.left &&
      tile.left + size <= viewport.left + viewport.width &&
      tile.top >= viewport.top &&
      tile.top + size <= viewport.top + viewport.height
    )
      return tile;
  }
  return null;
}

/** The same placement for a local input and one measured in a child frame. */
export function iconPosition(field: MenuBox, viewport: MenuBox) {
  if (field.icon?.hidden) return null;
  if (field.axes && (field.axes.b || field.axes.c)) return angledIcon(field, viewport);
  field = fieldBounds(field);
  const { left, inset } = field.icon ?? { left: false, inset: INSET };
  const right = viewport.left + viewport.width;
  const bottom = viewport.top + viewport.height;
  if (
    field.left + field.width <= viewport.left ||
    field.left >= right ||
    field.top + field.height <= viewport.top ||
    field.top >= bottom
  )
    return null;
  // A 32px input gets a 20px button. Bound the size for compact and tall controls.
  const preferred = iconSize(field.height);
  const { start, end } = rowEdges(field);
  // On a narrow field or a row of digits, shrink to a side margin before falling back inside.
  const inner = !field.group && field.width >= MIN_TEXT_WIDTH + inset + preferred;
  const margin = Math.max(start - viewport.left, right - end) - GAP;
  const above = field.top - viewport.top;
  const edge = left ? start + inset : end - inset;
  const insideRoom = left ? right - edge : edge - viewport.left;
  let room = edge < viewport.left || edge > right ? margin : Math.max(insideRoom, margin);
  if (!inner && margin >= MIN_ICON_SIZE) room = margin;
  else if (field.group && above >= MIN_ICON_SIZE) room = Math.min(room, above);
  const size = Math.min(preferred, Math.floor(viewport.height), Math.floor(room));
  if (size < MIN_ICON_SIZE) return null;
  const inside = left ? edge : edge - size;
  const outside = left ? start - GAP - size : end + GAP;
  const fits = (x: number) => x >= viewport.left && x + size <= right;
  // A narrow field may have no space on its preferred side, especially in a local fallback.
  const other = left ? end + GAP : start - GAP - size;
  const choices = inner ? [inside, outside, other] : [outside, other, inside];
  const x = choices.find(fits);
  if (x === undefined) return null;
  // When the row fills the viewport, keep the button clear of the last digit.
  const y = field.group && x === inside && above >= size ? field.top - size : field.top + (field.height - size) / 2;
  return { size, left: Math.round(x), top: Math.round(Math.max(viewport.top, Math.min(y, bottom - size))) };
}
