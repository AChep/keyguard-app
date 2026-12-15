import { isObject } from "../util/json";

// CSS matrix(a, b, c, d, tx, ty). The origin is carried separately as left/top.
// Keep the two axes through all hops. Bounding a rotated rectangle at each hop
// would grow it even when a later frame undoes that rotation.
export interface Axes {
  a: number;
  b: number;
  c: number;
  d: number;
}

export function compose(outer: Axes, inner: Axes): Axes {
  return {
    a: outer.a * inner.a + outer.c * inner.b,
    b: outer.b * inner.a + outer.d * inner.b,
    c: outer.a * inner.c + outer.c * inner.d,
    d: outer.b * inner.c + outer.d * inner.d,
  };
}

export function validAxes(m: unknown): m is Axes {
  if (!isObject(m)) return false;
  const { a, b, c, d } = m;
  if (typeof a !== "number" || typeof b !== "number" || typeof c !== "number" || typeof d !== "number") return false;
  const det = a * d - b * c;
  return Number.isFinite(det) && det !== 0;
}

/** A box with a viewport origin and dimensions in its own CSS pixels. */
export interface MenuBox {
  /** Omitted for the common case of translation alone. */
  axes?: Axes;
  /** Extra width on either side of a digit, relative to the field through every frame. */
  group?: { before: number; after: number };
  /** On a field only. Measured in its document, before translation. */
  icon?: { left: boolean; inset: number; focused?: boolean; hidden?: boolean };
  left: number;
  top: number;
  width: number;
  height: number;
}

export function mapPoint(box: MenuBox, x: number, y: number) {
  const m = box.axes;
  return {
    x: box.left + (m ? m.a * x + m.c * y : x),
    y: box.top + (m ? m.b * x + m.d * y : y),
  };
}

/** Map a field from a child viewport into its parent. */
export function mapBox(field: MenuBox, frame: MenuBox): MenuBox {
  const { x, y } = mapPoint(frame, field.left, field.top);
  const box = { ...field, left: x, top: y };
  if (frame.axes) box.axes = field.axes ? compose(frame.axes, field.axes) : frame.axes;
  return box;
}

export function sameBox(a: MenuBox | null, b: MenuBox | null): boolean {
  if (a === null || b === null) return a === b;
  return (
    a.axes?.a === b.axes?.a &&
    a.axes?.b === b.axes?.b &&
    a.axes?.c === b.axes?.c &&
    a.axes?.d === b.axes?.d &&
    a.left === b.left &&
    a.top === b.top &&
    a.width === b.width &&
    a.height === b.height &&
    a.group?.before === b.group?.before &&
    a.group?.after === b.group?.after &&
    a.icon?.left === b.icon?.left &&
    a.icon?.inset === b.icon?.inset &&
    a.icon?.focused === b.icon?.focused &&
    a.icon?.hidden === b.icon?.hidden
  );
}
