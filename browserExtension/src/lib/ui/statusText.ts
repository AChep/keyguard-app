// The localized texts of the extension's statuses and call errors, shared by
// the popup and the toolbar button's title; and the toolbar button's icon of
// each status.
import type { CallError, ExtensionStatus, ProtocolFailure } from "../background/api";
import { t, type I18nKey } from "../i18n";
import type { FillRefusal } from "../page/messages";
import type { ToolbarIcon } from "./toolbarIcons";

const TITLES: Record<ExtensionStatus["kind"], I18nKey> = {
  starting: "loading",
  connecting: "loading",
  connector_missing: "browser_extension_connector_missing_title",
  app_unavailable: "browser_extension_connection_failed_title",
  websocket_unavailable: "browser_extension_websocket_unavailable_title",
  integration_disabled: "browser_extension_integration_disabled_title",
  update_required: "browser_extension_update_required_title",
  extension_update_required: "browser_extension_extension_update_required_title",
  app_update_required: "browser_extension_app_update_required_title",
  unverified_host: "browser_extension_unverified_host_title",
  too_many_sessions: "browser_extension_too_many_sessions_title",
  wasm_unavailable: "browser_extension_wasm_unavailable_title",
  protocol_error: "browser_extension_error_disconnected",
  not_paired: "browser_extension_not_paired_title",
  unconfirmed: "browser_extension_unconfirmed_title",
  identity_recovery: "browser_extension_identity_missing_title",
  identity_conflict: "browser_extension_identity_conflict_title",
  pinned_key_mismatch: "browser_extension_key_mismatch_title",
  locked: "autofill_unlock_keyguard",
  unlocked: "browser_extension_name",
};

const PROTOCOL_TITLES: Record<ProtocolFailure, I18nKey> = {
  storage: "browser_extension_pairing_storage_title",
  private_browsing: "browser_extension_private_browsing_title",
  crypto: "browser_extension_crypto_failed_title",
  handshake: "browser_extension_handshake_failed_title",
  handshake_timeout: "browser_extension_handshake_timeout_title",
  suite: "browser_extension_suite_error_title",
  identity_interrupted: "browser_extension_identity_interrupted_title",
};

/** Show the negotiated key exchange only on the final, authorized connection. */
export function toolbarTitle(status: ExtensionStatus, keyExchange?: string): string {
  const title = statusTitle(status);
  if (!keyExchange || (status.kind !== "locked" && status.kind !== "unlocked")) return title;
  return `${title}\n${t("browser_extension_key_exchange", keyExchange)}`;
}

export function statusTitle(status: ExtensionStatus): string {
  if (status.kind === "protocol_error" && status.reason) return t(PROTOCOL_TITLES[status.reason]);
  if (status.kind === "not_paired" && status.upgrading) return t("browser_extension_verify_pairing_title");
  return t(TITLES[status.kind]);
}

/**
 * The toolbar button's icon of each status. `null` keeps the icon shown:
 * starting and connecting are short, and an icon of their own would flicker.
 */
const ICONS: Record<ExtensionStatus["kind"], ToolbarIcon | null> = {
  starting: null,
  connecting: null,
  connector_missing: "problem",
  app_unavailable: "off",
  websocket_unavailable: "off",
  integration_disabled: "off",
  update_required: "problem",
  extension_update_required: "problem",
  app_update_required: "problem",
  unverified_host: "security",
  too_many_sessions: "problem",
  wasm_unavailable: "problem",
  protocol_error: "problem",
  not_paired: "not_paired",
  unconfirmed: "not_paired",
  identity_recovery: "security",
  identity_conflict: "security",
  pinned_key_mismatch: "security",
  locked: "locked",
  unlocked: "ready",
};

/** The toolbar button's icon of [status], or `null` to keep the icon shown. */
export function toolbarIcon(status: ExtensionStatus): ToolbarIcon | null {
  return ICONS[status.kind];
}

/** The page refusals: each has its own text. */
const REFUSALS: Record<FillRefusal, I18nKey> = {
  no_form: "browser_extension_error_no_form",
  identity_incomplete: "browser_extension_identity_incomplete",
  card_incomplete: "browser_extension_card_incomplete",
  nothing_to_fill: "browser_extension_error_nothing_to_fill",
  no_otp_field: "browser_extension_error_no_otp_field",
  not_editable: "browser_extension_error_not_editable",
  field_gone: "browser_extension_error_page_changed",
  field_opted_out: "browser_extension_error_field_opted_out",
  field_hidden: "browser_extension_error_field_hidden",
  field_off_screen: "browser_extension_error_field_off_screen",
  field_covered: "browser_extension_error_field_covered",
  popup_covered: "browser_extension_error_popup_covered",
  frame_hidden: "browser_extension_error_frame_hidden",
  frame_unchecked: "browser_extension_error_frame_unchecked",
  origin: "browser_extension_error_page_changed",
};

const ERRORS: Partial<Record<CallError, I18nKey>> = {
  alias_failed: "browser_extension_alias_failure",
  ...REFUSALS,
  user_denied: "browser_extension_error_user_denied",
  approval_timeout: "browser_extension_error_approval_timeout",
  vault_locked: "browser_extension_error_vault_locked",
  not_supported: "browser_extension_error_not_supported",
  not_allowed: "browser_extension_error_not_allowed",
  busy: "browser_extension_error_busy",
  disconnected: "browser_extension_error_disconnected",
  pairing_mismatch: "browser_extension_error_pairing_mismatch",
  popup_unavailable: "browser_extension_error_popup_unavailable",
  unauthorized: "browser_extension_error_unauthorized",
  unsupported_page: "browser_extension_page_unsupported_text",
};

export function errorText(error: CallError): string {
  return t(ERRORS[error] ?? "error_failed_unknown");
}
