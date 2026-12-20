import { readdirSync, readFileSync } from "node:fs";
import path from "node:path";

/** Written by `pnpm generate:licenses`, see scripts/rust-licenses.ts. */
export const RUST_LICENSES_FILE = "src/generated/rust-licenses.json";

/** One license text of the Rust crates in the Wasm crypto. */
export interface RustLicense {
  /** The SPDX ID. */
  id: string;
  name: string;
  text: string;
  /** `<name> <version>` of the crates under this text. */
  crates: string[];
}

const LICENSE_FILE = /^(licen[cs]e|copying|notice)/i;

const RULE = "=".repeat(80);

const compare = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);

/** Line endings of a Windows checkout, and blank lines around the text, don't change the file. */
export function normalize(text: string): string {
  return text
    .replace(/\r\n?/g, "\n")
    .replace(/^\s*\n/, "")
    .trimEnd();
}

/** The license files of a directory, by name, or `undefined` if it has none. */
function licenseTexts(directory: string): string[] | undefined {
  let names: string[];
  try {
    names = readdirSync(directory, { withFileTypes: true })
      .filter((it) => it.isFile() && LICENSE_FILE.test(it.name))
      .map((it) => it.name)
      .sort(compare);
  } catch {
    return undefined;
  }
  if (names.length === 0) return undefined;
  return names.map((name) => normalize(readFileSync(path.join(directory, name), "utf8")));
}

export function section(heading: string[], texts: string[]): string {
  return [RULE, ...heading, RULE, "", texts.join("\n\n")].join("\n");
}

function rustLicenses(root: string): RustLicense[] {
  try {
    return JSON.parse(readFileSync(path.join(root, RUST_LICENSES_FILE), "utf8")) as RustLicense[];
  } catch (error) {
    throw new Error(`Can't read ${RUST_LICENSES_FILE}, run \`pnpm generate\``, { cause: error });
  }
}

/** Resolve fallback licenses and generated Rust notices relative to browserShared. */
export function bundleNotices(
  root: string,
  product: string,
  packageDirectories: Iterable<string>,
  extraSections: string[] = [],
  fallbackRoot?: string,
): string {
  const packages = [...new Set(packageDirectories)]
    .map((directory) => {
      const { name, version, license } = JSON.parse(readFileSync(path.join(directory, "package.json"), "utf8")) as {
        name: string;
        version: string;
        license?: unknown;
      };
      const ids = (typeof license === "string" ? license.split(/[\s()]+/) : []).filter(
        (it) => it.length > 0 && it !== "AND" && it !== "OR",
      );
      if (!ids.length || !ids.every((it) => ALLOWED_LICENSES.has(it))) {
        throw new Error("Disallowed bundled license for " + name + ": " + JSON.stringify(license));
      }
      return { directory, name, version, license: String(license) };
    })
    .sort((a, b) => compare(a.name, b.name) || compare(a.version, b.version));
  const sections = packages.map(({ directory, name, version, license }) => {
    const texts =
      licenseTexts(directory) ??
      licenseTexts(path.join(root, "licenses/npm", name)) ??
      (fallbackRoot && licenseTexts(path.join(fallbackRoot, "licenses/npm", name)));
    if (!texts) {
      throw new Error(`${name} publishes no license file: add its license texts to licenses/npm/${name}/`);
    }
    return section([`${name} ${version}`, `License: ${license}`], texts);
  });
  sections.push(...extraSections);
  for (const license of rustLicenses(root)) {
    sections.push(
      section(
        [`Rust crates: ${license.crates.join(", ")}`, `License: ${license.name} (${license.id})`],
        [normalize(license.text)],
      ),
    );
  }
  const header = "The Keyguard " + product + " includes the third-party software below, under these licenses.";
  return [header, ...sections].join("\n\n") + "\n";
}

// Require every SPDX identifier in a bundled npm license to be allowed.
const ALLOWED_LICENSES = new Set([
  "0BSD",
  "Apache-2.0",
  "BSD-1-Clause",
  "BSD-2-Clause",
  "BSD-3-Clause",
  "CC0-1.0",
  "ISC",
  "MIT",
  "MIT-0",
  "NCSA",
  "Unicode-3.0",
  "Unlicense",
  "Zlib",
]);
