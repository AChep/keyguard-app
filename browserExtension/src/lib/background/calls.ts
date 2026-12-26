// The call helpers that the background's controllers share: the error a call
// fails with, and the copies the app releases to the clipboard.
import { MessageTooDeep, MessageTooLarge } from "../protocol/framing";
import {
  InvalidResponse,
  type HandleRequest,
  type RequestOf,
  type RequestType,
  type ResponseOf,
} from "../protocol/messages";
import { ProtocolError, SessionClosed } from "../protocol/session";
import type { CallError } from "./api";

/** A call failed; `code` is a [CallError]. */
export class CallFailure extends Error {
  constructor(
    readonly code: CallError,
    options?: ErrorOptions,
  ) {
    super(code, options);
    this.name = "CallFailure";
  }
}

/** What [releaseCopy] needs of the app session. */
interface Releaser {
  request<T extends RequestType>(type: T, fields: RequestOf<T>, signal?: AbortSignal): Promise<ResponseOf<T>>;
}

/**
 * The secret a copy of [action] writes to the clipboard, which the app
 * releases for [request]'s handle and page: the password, through a `fill`,
 * or the one-time password. The popup's copies and those of the card beside
 * the inline menu take it.
 */
export async function releaseCopy(
  app: Releaser,
  action: "copy_password" | "copy_totp",
  request: HandleRequest,
  signal?: AbortSignal,
): Promise<string> {
  if (action === "copy_totp") return (await app.request("totp", request, signal)).code;
  const { password } = await app.request("fill", request, signal);
  if (password === undefined) throw new CallFailure("invalid_response");
  return password;
}

export function callErrorOf(error: unknown): CallError {
  if (error instanceof CallFailure) return error.code;
  if (error instanceof ProtocolError) return error.code || "unknown";
  if (error instanceof SessionClosed) return "disconnected";
  if (error instanceof InvalidResponse) return "invalid_response";
  if (error instanceof MessageTooLarge) return "too_large";
  if (error instanceof MessageTooDeep) return "invalid_request";
  return "unknown";
}
