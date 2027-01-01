import type { ExtensionStatus, ProtocolFailure } from "./api";
import type { TransportKind } from "../transport/transport";
import { PairingStorageError } from "../pairing/store";
import { ProtocolError } from "../protocol/session";
import { InvalidResponse, PROTOCOL_ERROR_CODES } from "../protocol/messages";
import { isPrivateBrowsingRefusal } from "../storage/indexedDb";
import { errorDetail } from "../util/errorDetail";

// Unknown codes are arbitrary strings from the peer.
const APP_ERRORS: ReadonlySet<string> = new Set(PROTOCOL_ERROR_CODES);

export function failureDetail(stage: string, error: unknown): string {
  if (error instanceof PairingStorageError) return `IndexedDB.${error.operation}: ${errorDetail(error.cause)}`;
  if (error instanceof ProtocolError) return `${stage}: ${APP_ERRORS.has(error.code) ? error.code : "ProtocolError"}`;
  if (error instanceof InvalidResponse) return `${stage}: InvalidResponse`;
  return `${stage}: ${errorDetail(error)}`;
}

/** The status of a session that failed with [error]. A storage failure takes precedence over [reason]. */
export function protocolFailure(stage: string, error: unknown, reason?: ProtocolFailure): ExtensionStatus {
  if (error instanceof PairingStorageError) {
    reason = isPrivateBrowsingRefusal(error.cause) ? "private_browsing" : "storage";
  }
  return { kind: "protocol_error", reason, detail: failureDetail(stage, error) };
}

/** The popup shows and copies the very same report. Never serialize the whole status. */
export function connectionReport(
  status: ExtensionStatus,
  transport: TransportKind,
  browser: string,
  version: string,
): string | undefined {
  switch (status.kind) {
    case "connector_missing":
    case "app_unavailable":
    case "websocket_unavailable":
    case "wasm_unavailable":
    case "protocol_error": {
      const failure = (status.kind === "protocol_error" && status.reason) || status.kind;
      return [`Keyguard ${version} · ${browser}`, `${transport} / ${failure}`, status.detail]
        .filter(Boolean)
        .join("\n");
    }
    default:
      return undefined;
  }
}
