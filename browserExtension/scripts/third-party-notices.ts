import { readFileSync } from "node:fs";
import path from "node:path";
import { bundleNotices, normalize, section } from "../../browserShared/scripts/third-party-notices";

export const NOTICES_FILE = "THIRD_PARTY_NOTICES.txt";

export function thirdPartyNotices(root: string, packageDirectories: Iterable<string>): string {
  return bundleNotices(
    path.join(root, "../browserShared"),
    "browser extension",
    packageDirectories,
    [
      section(
        ["Material Icons, Copyright Google LLC", "License: Apache-2.0"],
        [normalize(readFileSync(path.join(root, "licenses/material-icons/LICENSE"), "utf8"))],
      ),
      section(
        ["Feather Icons, Copyright Cole Bemis", "License: MIT"],
        [normalize(readFileSync(path.join(root, "licenses/feather/LICENSE"), "utf8"))],
      ),
    ],
    root,
  );
}
