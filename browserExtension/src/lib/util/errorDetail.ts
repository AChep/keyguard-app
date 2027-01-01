import { NativeCryptoError } from "@keyguard/browser-shared/noise";

// Exception messages can contain URLs, paths and data supplied by the peer.
// Send only known exception names and texts to the popup.
const SAFE_TEXTS = new Set([
  "Attempting to use a disconnected port object",
  "AbortError",
  "ConstraintError",
  "DataCloneError",
  "DataError",
  "InvalidAccessError",
  "InvalidStateError",
  "NotFoundError",
  "NotReadableError",
  "OperationError",
  "QuotaExceededError",
  "ReadOnlyError",
  "SecurityError",
  "TimeoutError",
  "TransactionInactiveError",
  "UnknownError",
  "VersionError",
  "CompileError",
  "LinkError",
  "RuntimeError",
  "RangeError",
  "ReferenceError",
  "SyntaxError",
  "TypeError",
]);

export function errorDetail(error: unknown): string {
  // The crypto bridge supplies local operation names and a fixed set of codes.
  if (error instanceof NativeCryptoError) return error.message;
  const texts = error instanceof Error ? [error.name, error.message] : [];
  return texts.find((text) => SAFE_TEXTS.has(text)) ?? "Error";
}
