// Menus and hosted card groups use the same top-down frame indices.
// Each protocol limits how far it can follow a path independently.
export function indexOfFrame(parent: Window, child: Window | null): number {
  for (let i = 0; i < parent.length; i++) if (parent[i] === child) return i;
  return -1;
}

/** From the top down. A detached frame or an inaccessible path has no anchor. */
export function framePath(win: Window, maxDepth: number): number[] | null {
  const path: number[] = [];
  try {
    while (win !== win.top) {
      if (path.length >= maxDepth || !win.parent || win.parent === win) return null;
      const parent = win.parent;
      const index = indexOfFrame(parent, win);
      if (index < 0) return null;
      path.unshift(index);
      win = parent;
    }
    return path;
  } catch {
    return null;
  }
}
