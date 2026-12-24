// The extension can support a newer protocol than the desktop app in this checkout.
// Use the versioned compatibility snapshots for its wire messages.
import { existsSync, readFileSync } from "node:fs";
import type { JsonObject } from "../../src/lib/protocol/framing";
import { PROTOCOL_VERSIONS } from "../../src/lib/protocol/messages";

export interface Exchange {
  request: JsonObject;
  response: JsonObject;
}

/** The messages of a protocol version, as `compatibility/v<version>.json` freezes them. */
export interface Corpus {
  exchanges: Record<string, Exchange>;
  events: JsonObject[];
  errors: JsonObject[];
}

export const { exchanges, events, errors } = frozen(PROTOCOL_VERSIONS.max);
// Use live fixtures for requests and fields added since the frozen v2 snapshot.
for (const type of [
  "totp_step",
  "save_preview",
  "suggest_cards",
  "fill_card",
  "suggest_identities",
  "fill_identity",
  "suggest_keys",
  "fill_key",
  "search",
  "list_links",
  "list_email_alias_providers",
  "create_email_alias",
  "pair_confirm",
]) {
  exchanges[type] = JSON.parse(
    readFileSync(new URL(`../../protocol/fixtures/${type}.json`, import.meta.url), "utf8"),
  ) as Exchange;
}

/** The protocol versions the extension speaks, PROTOCOL_VERSIONS.min to max. */
export const supportedVersions: number[] = Array.from(
  { length: PROTOCOL_VERSIONS.max - PROTOCOL_VERSIONS.min + 1 },
  (_, i) => PROTOCOL_VERSIONS.min + i,
);

/** The frozen messages of protocol [version]. */
export function frozen(version: number): Corpus {
  const file = new URL(`../../protocol/compatibility/v${version}.json`, import.meta.url);
  if (!existsSync(file)) {
    throw new Error(`No compatibility snapshot of protocol v${version}: add protocol/compatibility/v${version}.json`);
  }
  return JSON.parse(readFileSync(file, "utf8")) as Corpus;
}

/** A copy of the fields of the request of [type], as the extension passes them: without `id` and `type`. */
export function requestFields(type: string): JsonObject {
  const { id: _, type: _type, ...fields } = exchange(type).request;
  return structuredClone(fields);
}

/** A copy of the fields of the response of [type], as the app answers: without `id` and `ok`. */
export function responseFields(type: string): JsonObject {
  const { id: _, ok: _ok, ...fields } = exchange(type).response;
  return structuredClone(fields);
}

function exchange(type: string): Exchange {
  const exchange = exchanges[type];
  if (exchange === undefined) throw new Error(`No fixture for ${type}`);
  return exchange;
}
