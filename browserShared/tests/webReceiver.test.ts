import { expect, it, vi } from "vitest";
import { IncomingItem } from "../src/sharing/receive";
import { concatBytes, toHex, utf8 } from "../src/bytes";

const chunk = 15 * 1024;

function packet(index: number, bytes: Uint8Array, offset = 0) {
  return concatBytes(Uint8Array.of(index, offset >>> 16, offset >>> 8, offset), bytes);
}

async function begin(manifest: unknown) {
  const bytes = utf8(JSON.stringify(manifest));
  const item = new IncomingItem(bytes.length);
  expect(item.progress).toBeUndefined();
  expect(await item.accept(packet(0, bytes))).toBe(bytes.length);
  return item;
}

async function file(data: Uint8Array<ArrayBuffer>) {
  return {
    name: "sample",
    size: data.length,
    sha256: toHex(new Uint8Array(await crypto.subtle.digest("SHA-256", data))),
  };
}

it("completes a field-only transfer once and preserves duplicate labels and literal content", async () => {
  const fields = [
    { label: "Example", value: "<script>" },
    { label: "Example", value: "🌱\n" },
  ];
  const item = await begin({ fields, files: [] });
  expect(item.progress).toBe(100);
  expect(item.finish()).toEqual({ fields, files: [] });
  expect(() => item.finish()).toThrow();
  await expect(item.accept(packet(0, utf8("x")))).rejects.toThrow();
});

it("checks file-only manifests including empty and multi-window files", async () => {
  const empty = new Uint8Array(0);
  const bytes = Uint8Array.from({ length: 72023 }, (_, i) => i);
  const manifest = { fields: [], files: [await file(empty), await file(bytes), await file(empty)] };
  const size = utf8(JSON.stringify(manifest)).length;
  const item = await begin(manifest);
  expect(item.progress).toBe(0);
  expect(() => item.finish()).toThrow();
  for (let offset = 0; offset < bytes.length; offset += chunk) {
    const ack = await item.accept(packet(2, bytes.subarray(offset, offset + chunk), offset));
    const received = size + Math.min(offset + chunk, bytes.length);
    expect(item.progress).toBe(Math.floor((100 * received) / (size + bytes.length)));
    if (offset < 3 * chunk) expect(ack).toBeUndefined();
    else expect(ack).toBe(received);
  }
  expect(item.progress).toBe(100);
  expect(item.finish().files.map((f) => f.data)).toEqual([empty, bytes, empty]);
});

it("refuses extra ordinals before they can overwrite a completed file", async () => {
  const bytes = new Uint8Array(chunk + 1).fill(7);
  const item = await begin({ fields: [], files: [await file(bytes)] });
  await item.accept(packet(1, bytes.subarray(0, chunk)));
  await item.accept(packet(1, bytes.subarray(chunk), chunk));
  await expect(item.accept(packet(2, new Uint8Array(chunk)))).rejects.toThrow();
  expect(item.progress).toBe(100);
  expect(item.finish().files[0]!.data).toEqual(bytes);
});

it.each(["mid-file", "after the final acknowledgement"])("wipes each file once when canceled %s", async (when) => {
  const first = Uint8Array.of(1);
  const last = new Uint8Array(chunk + 1).fill(2);
  const item = await begin({ fields: [], files: [await file(first), await file(last)] });
  await item.accept(packet(1, first));
  await item.accept(packet(2, last.subarray(0, chunk)));
  if (when !== "mid-file") await item.accept(packet(2, last.subarray(chunk), chunk));

  const fill = vi.spyOn(Uint8Array.prototype, "fill");
  try {
    item.discard();
    const buffers = fill.mock.contexts.filter((value) => value instanceof Uint8Array);
    expect(buffers.map((buffer) => buffer.length).sort((a, b) => a - b)).toEqual([first.length, last.length]);
    for (const buffer of buffers) expect(buffer.every((byte) => byte === 0)).toBe(true);
  } finally {
    fill.mockRestore();
  }
});

it("accepts 512 fields and rejects 513 even when the manifest fits in one chunk", async () => {
  const field = { label: "x", value: "y" };
  const fields = Array(512).fill(field);
  const item = await begin({ fields, files: [] });
  expect(item.finish().fields).toHaveLength(512);
  const oversized = { fields: [...fields, field], files: [] };
  expect(utf8(JSON.stringify(oversized)).length).toBeLessThanOrEqual(chunk);
  await expect(begin(oversized)).rejects.toThrow();
});

it("refuses over-budget or invalid manifests before allocating file buffers", async () => {
  for (const size of [0, -1, 1.5, NaN, 256 * 1024 + 1]) expect(() => new IncomingItem(size)).toThrow();
  const info = await file(Uint8Array.of(1));
  const field = { label: "Name", value: "example" };
  for (const manifest of [
    { fields: [], files: [] },
    { fields: [field] },
    { fields: [field], files: [], other: "extra" },
    { fields: [{ ...field, value: false }], files: [] },
    { fields: [{ ...field, secret: "extra" }], files: [] },
    { fields: [], files: Array(6).fill(info) },
    { fields: [], files: [info, { ...info, size: 10 * 1024 * 1024 }] },
    { fields: [], files: [{ ...info, size: -1 }] },
    { fields: [], files: [{ ...info, sha256: "missing" }] },
  ])
    await expect(begin(manifest)).rejects.toThrow();
});

it("rejects a skipped ordinal, repeated offset, wrong size, digest mismatch and late writes", async () => {
  const bytes = Uint8Array.of(1, 2);
  const info = await file(bytes);
  for (const invalid of [
    packet(2, bytes),
    packet(1, bytes, 1),
    packet(1, bytes.subarray(1)),
    packet(1, Uint8Array.of(1, 3)),
  ]) {
    const item = await begin({ fields: [], files: [info] });
    await expect(item.accept(invalid)).rejects.toThrow();
    item.discard();
    expect(() => item.finish()).toThrow();
  }
  const item = await begin({ fields: [], files: [info] });
  await item.accept(packet(1, bytes));
  await expect(item.accept(packet(1, bytes))).rejects.toThrow();
  item.discard();
  expect(() => item.finish()).toThrow();
  await expect(item.accept(packet(1, bytes))).rejects.toThrow();
});

it("ignores optional metadata without carrying it into the delivered selection", async () => {
  const info = await file(new Uint8Array(0));
  const meta = { future: "ignored" };
  const field = { label: "Login", value: "alice" };
  const item = await begin({ meta, fields: [{ ...field, meta }], files: [{ ...info, meta }] });
  expect(item.finish()).toEqual({ fields: [field], files: [{ name: "sample", data: new Uint8Array(0) }] });
  await expect(begin({ fields: [{ ...field, meta: true }], files: [] })).rejects.toThrow();
});
