import type { Plugin } from "vite";

/** The innermost npm package of a module ID, or `null` for first-party code. */
function modulePackage(id: string) {
  const path = id.split("?")[0]!;
  const index = path.lastIndexOf("/node_modules/");
  if (path.startsWith("\0") || index < 0) return null;
  const segments = path.slice(index + "/node_modules/".length).split("/");
  const name = segments[0]!.startsWith("@") ? segments.slice(0, 2).join("/") : segments[0]!;
  return { name, directory: path.slice(0, index + "/node_modules/".length + name.length) };
}

/** Only count modules that made it into a chunk, including split and lazy chunks. */
export function bundlePolicy(host: "extension" | "website", packages: Set<string>): Plugin {
  return {
    name: "keyguard:bundle-policy",
    apply: "build",
    generateBundle(_options, bundle) {
      for (const output of Object.values(bundle)) {
        if (output.type !== "chunk") continue;
        for (const id of output.moduleIds) {
          const pkg = modulePackage(id);
          if (pkg) packages.add(pkg.directory);
          if (host === "website") {
            if (
              id.includes("/browserExtension/") ||
              id.includes("/browserShared/src/sharing/fill.ts") ||
              (pkg && pkg.name !== "uqr" && pkg.name !== "@bufbuild/protobuf")
            ) {
              this.error("Unexpected web receiver module " + id);
            }
          } else if (id.includes("/server/web/") || id.includes("/browserShared/src/sharing/receive.ts")) {
            this.error("Unexpected extension module " + id);
          }
        }
      }
    },
  };
}
