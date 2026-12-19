// Safari: the native handler of the app extension that contains the web
// extension. Safari routes `runtime.sendNativeMessage` to it, whatever the
// application name. It writes the clipboard and opens the toolbar popover,
// which Safari's background can't do itself.
import { isObject } from "../util/json";

/** The application name of `runtime.sendNativeMessage`. Safari ignores it. */
export const APPEX_APPLICATION = "com.artemchep.keyguard";

/** The messages the handler takes. */
export type AppexMessage = { command: "copy"; text: string } | { command: "showPopover" };

/** `runtime.sendNativeMessage` of the application. */
export type SendNativeMessage = (application: string, message: AppexMessage) => Promise<unknown>;

/**
 * Sends [message] to the handler. True when it answered `{ ok: true }`;
 * false for `{ ok: false, error }`, another answer, or a failed call.
 */
export async function sendToAppex(send: SendNativeMessage, message: AppexMessage): Promise<boolean> {
  try {
    const reply = await send(APPEX_APPLICATION, message);
    if (isObject(reply) && reply.ok === true) return true;
    console.warn(`Keyguard: the app extension refused "${message.command}"`, reply);
  } catch (error) {
    console.warn(`Keyguard: the app extension didn't answer "${message.command}"`, error);
  }
  return false;
}

/**
 * Opens the popup: `action.openPopup()` where the browser has it, otherwise,
 * or when it fails, the handler's `showPopover`. Call it before anything
 * awaits: `openPopup()` may need the user's input. Safari only: elsewhere the
 * message would start the native messaging host.
 */
export async function openPopupOrPopover(
  action: { openPopup?: (options?: PopupOptions) => Promise<void> },
  send: SendNativeMessage,
  windowId?: number,
): Promise<void> {
  if (typeof action.openPopup === "function") {
    try {
      await action.openPopup(popupOptions(windowId));
      return;
    } catch {
      // The popover instead.
    }
  }
  if (!(await sendToAppex(send, { command: "showPopover" }))) throw new Error("The popover didn't open");
}

/** The options of `action.openPopup()`: the window, or else the current one. */
export interface PopupOptions {
  windowId?: number;
}

function popupOptions(windowId: number | undefined): PopupOptions | undefined {
  return windowId === undefined ? undefined : { windowId };
}

/** The part of `browser` that opens the popup. */
export interface PopupBrowser {
  action: { openPopup(options?: PopupOptions): Promise<void> };
  runtime: { sendNativeMessage(application: string, message: AppexMessage): Promise<unknown> };
}

/**
 * Opens the popup, in window [windowId] or else the current one:
 * `action.openPopup()`, or on Safari [openPopupOrPopover]. Call it before
 * anything awaits, from the user's input: Firefox before 149 opens the popup
 * only then.
 */
export function openActionPopup(api: PopupBrowser, safari: boolean, windowId?: number): Promise<void> {
  if (!safari) return api.action.openPopup(popupOptions(windowId));
  return openPopupOrPopover(
    api.action,
    (application, message) => api.runtime.sendNativeMessage(application, message),
    windowId,
  );
}
