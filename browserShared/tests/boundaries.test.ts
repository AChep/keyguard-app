import { readFileSync, readdirSync } from "node:fs";
import { dirname, resolve, relative, sep } from "node:path";
import ts from "typescript";
import { expect, it } from "vitest";
import { bundlePolicy } from "../scripts/bundle-policy";

const root = resolve(import.meta.dirname, "../..");
const prefix = "@keyguard/browser-shared/";

function imports(folder: string) {
  const base = resolve(root, folder);
  return readdirSync(base, { recursive: true, encoding: "utf8" })
    .filter((file) => /\.(ts|svelte)$/.test(file) && !file.startsWith("generated" + sep))
    .flatMap((file) => {
      const path = resolve(base, file);
      const source = readFileSync(path, "utf8");
      const code = file.endsWith(".svelte")
        ? Array.from(source.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/g), (match) => match[1]).join("\n")
        : source;
      return ts.preProcessFile(code, true, true).importedFiles.map(({ fileName: id }) => ({ path, id }));
    });
}

it("keeps the shared runtime independent of applications, build tools and Node", () => {
  const dependencies = new Set(["@bufbuild/protobuf", "@bufbuild/protobuf/codegenv2", "keyguard-crypto-wasm", "uqr"]);
  for (const { path, id } of imports("browserShared/src")) {
    if (id.startsWith(".")) {
      const target = relative(resolve(root, "browserShared/src"), resolve(dirname(path), id));
      expect(target.startsWith(".."), path + " imports " + id).toBe(false);
    } else {
      expect(dependencies.has(id), path + " imports " + id).toBe(true);
    }
  }
});

it("limits each host to its public entry points, including type-only imports", () => {
  for (const folder of ["browserExtension/src", "browserExtension/entrypoints", "server/web/receiver"]) {
    const site = folder === "server/web/receiver";
    const host = resolve(root, site ? "server/web/receiver" : "browserExtension");
    const allowed = site ? ["receive", "qr", "wasm"] : ["fill", "qr", "wasm", "bytes", "pairing", "noise"];
    for (const { path, id } of imports(folder)) {
      if (id.startsWith(".")) {
        // Email alias icons come from the app's Compose resources.
        if (
          !site &&
          id.includes("/composeResources/drawable-xhdpi/ic_logo_email_relay_") &&
          id.endsWith(".png?no-inline")
        )
          continue;
        const target = relative(host, resolve(dirname(path), id));
        expect(target.startsWith(".."), path + " imports " + id).toBe(false);
      } else if (id.startsWith("@keyguard/")) {
        expect(
          allowed.map((name) => prefix + name),
          path,
        ).toContain(id);
      } else {
        expect(id, path).not.toMatch(/^(keyguard-crypto-wasm|uqr|@bufbuild\/protobuf)(\/|$)/);
      }
    }
  }
});

it("allowlists exact package names in website chunks, including nested pnpm paths", () => {
  const packages = new Set<string>();
  const generate = bundlePolicy("website", packages).generateBundle;
  if (typeof generate !== "function") throw new Error("Expected a bundle hook");
  const context = {
    error(message: string) {
      throw new Error(message);
    },
  };
  const bundle = (...moduleIds: string[]) =>
    Reflect.apply(generate, context, [{}, { main: { type: "chunk", moduleIds } }, false]);
  const qr = "/node_modules/uqr";
  const protobuf = "/node_modules/.pnpm/@bufbuild+protobuf@2/node_modules/@bufbuild/protobuf";
  bundle(qr + "/index.js?import", protobuf + "/dist/index.js");
  expect(packages).toEqual(new Set([qr, protobuf]));
  expect(() => bundle("/node_modules/@sample/uqr/index.js")).toThrow("Unexpected web receiver module");
});
