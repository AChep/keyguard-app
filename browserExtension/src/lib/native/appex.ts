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

/** The part of `browser` that opens the popup. */
export interface PopupBrowser {
  action: { openPopup?(options?: { windowId: number }): Promise<void> };
  runtime: { sendNativeMessage: SendNativeMessage };
  windows: {
    getLastFocused(options: { populate: true }): Promise<{
      id?: number;
      focused: boolean;
      tabs?: { id?: number; active: boolean }[];
    }>;
  };
}

/** A popup for a particular tab, valid while its menu or shortcut is still active. */
export interface PopupTarget {
  windowId?: number;
  tabId: number;
  current(): boolean;
}

/**
 * Opens the toolbar popup in [target]'s window or the current one. Call it in
 * the input handler when possible. Firefox before 149 can refuse a request
 * that came through the inline menu's port.
 */
export async function openActionPopup(api: PopupBrowser, safari: boolean, target?: PopupTarget): Promise<void> {
  if (api.action.openPopup) {
    try {
      await api.action.openPopup(target?.windowId === undefined ? undefined : { windowId: target.windowId });
      return;
    } catch (error) {
      if (!safari) throw error;
    }
  } else if (!safari) throw new Error("The browser can't open the popup");

  // Only Safari routes this message to the app extension. Its handler can
  // show a popover in the active window. Recheck the tab after the failed attempt.
  if (target) {
    const win = await api.windows.getLastFocused({ populate: true }).catch(() => null);
    if (!win?.focused || (target.windowId !== undefined && win.id !== target.windowId)) return;
    if (!win.tabs?.some((tab) => tab.active && tab.id === target.tabId) || !target.current()) return;
  }
  const send: SendNativeMessage = (application, message) => api.runtime.sendNativeMessage(application, message);
  if (!(await sendToAppex(send, { command: "showPopover" }))) throw new Error("The popover didn't open");
}
