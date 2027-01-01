<script lang="ts">
  import { browser } from "wxt/browser";
  import ErrorDetails from "./ErrorDetails.svelte";
  import PhoneLauncher from "./PhoneLauncher.svelte";
  import type { CallMethod, ExtensionStatus, PopupStatus } from "../../src/lib/background/api";
  import { t, tp, type I18nKey, type I18nPluralKey } from "../../src/lib/i18n";
  import {
    OptionsStore,
    watchOptions,
    type ExtensionOptions,
    type ObservableStorageArea,
  } from "../../src/lib/options/store";
  import Code from "../../src/lib/ui/components/Code.svelte";
  import ConnectionSelect from "../../src/lib/ui/components/ConnectionSelect.svelte";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import LoadingIndicator from "../../src/lib/ui/components/LoadingIndicator.svelte";
  import Logo from "../../src/lib/ui/components/Logo.svelte";
  import Wordmark from "../../src/lib/ui/components/Wordmark.svelte";
  import type { IconName } from "../../src/lib/ui/icons";
  import { WEBSOCKET_PAIRING_WINDOW_MINUTES } from "../../src/lib/transport/endpoint";
  import { callErrorCode, type PopupClient } from "../../src/lib/ui/popupClient";
  import { errorText, statusTitle } from "../../src/lib/ui/statusText";

  const DOCS_URL = "https://keyguard.dev/docs/browser-extension/";
  const SLOW_LOADING_MS = 1_000;

  interface Props {
    start?: () => void;
    client: PopupClient;
    status: PopupStatus;
    statusRevision: number;
    choice: boolean;
  }

  let { client, status, statusRevision, start, choice }: Props = $props();

  /**
   * The calls in flight, which disable their buttons: the action's, and the
   * code comparison's apart from it, as the pending `pair` holds the action's.
   */
  const busy = $state({ action: false, compare: false });
  /** The error of the last call: about the status it was made in. */
  let error = $state.raw<{ revision: number; text: string } | null>(null);

  /** A message: its key, or a plural's key and count. */
  type Message = I18nKey | { plural: I18nPluralKey; count: number };

  function messageText(message: Message): string {
    return typeof message === "string" ? t(message) : tp(message.plural, message.count, message.count);
  }

  interface Content {
    text?: Message;
    action?: { label: I18nKey; method: CallMethod; icon: IconName };
    docs?: boolean;
    /** The docs, linked within the text. */
    textDocs?: boolean;
    /** Offers the phone, in place of a desktop app that this browser can't use. Never around a warning. */
    phone?: boolean;
    progress?: boolean;
    danger?: boolean;
    /** WebSocket and signed pairings require confirmation in the browser too (protocol §8). */
    compare?: boolean;
  }

  const RETRY = { label: "retry", method: "retry", icon: "refresh" } as const;
  const PAIR = { label: "browser_extension_pair_button", method: "pair", icon: "link" } as const;
  const VERIFY = { label: "verify", method: "pair", icon: "check" } as const;
  const CONFIRM = { label: "browser_extension_confirm_button", method: "confirm", icon: "check" } as const;

  function content(status: ExtensionStatus): Content {
    switch (status.kind) {
      case "starting":
      case "connecting":
        return { progress: true };
      case "connector_missing":
        return { text: "browser_extension_connector_missing_text", action: RETRY, textDocs: true, phone: true };
      case "app_unavailable":
        return { text: "browser_extension_connection_failed_text", action: RETRY, textDocs: true, phone: true };
      case "websocket_unavailable":
        return { text: "browser_extension_websocket_unavailable_text", action: RETRY, textDocs: true, phone: true };
      case "integration_disabled":
        return { text: "browser_extension_integration_disabled_text", docs: true, phone: true };
      case "update_required":
        return { text: "browser_extension_update_required_text", action: RETRY, docs: true, phone: true };
      case "extension_update_required":
        return { text: "browser_extension_extension_update_required_text", action: RETRY, docs: true, phone: true };
      case "app_update_required":
        return { text: "browser_extension_app_update_required_text", action: RETRY, phone: true };
      case "unverified_host":
        return { text: "browser_extension_unverified_host_text", docs: true, danger: true };
      case "too_many_sessions":
        return { text: "browser_extension_too_many_sessions_text", action: RETRY, phone: true };
      case "wasm_unavailable":
        // Without the phone, which needs the same encryption module.
        return { text: "browser_extension_wasm_unavailable_text", action: RETRY, docs: true };
      case "protocol_error":
        if (status.reason === "private_browsing") {
          return { text: "browser_extension_private_browsing_text", action: RETRY, textDocs: true };
        }
        return { action: RETRY, phone: status.reason !== "crypto" };
      case "not_paired": {
        const { pairing, upgrading, webSocket } = status;
        if (pairing.phase === "starting") return { progress: true };
        if (pairing.phase === "confirm") {
          if ((webSocket || status.signed) && !pairing.matched) {
            return {
              text: upgrading
                ? "browser_extension_verify_pairing_code"
                : "browser_extension_pairing_code_websocket_text",
              compare: true,
            };
          }
          return { text: upgrading ? "browser_extension_confirm_code_text" : "browser_extension_pairing_code_text" };
        }
        if (pairing.phase === "failed" && pairing.error === "vault_locked" && !upgrading) {
          return { text: "browser_extension_pair_locked_text", action: { ...RETRY, method: "pair" }, phone: true };
        }
        // WebSocket requires opening the pairing window in the app, even for verification.
        const text: Message = webSocket
          ? {
              plural: upgrading
                ? "browser_extension_verify_websocket_text_plural"
                : "browser_extension_not_paired_websocket_text_plural",
              count: WEBSOCKET_PAIRING_WINDOW_MINUTES,
            }
          : upgrading
            ? "browser_extension_identity_migrate"
            : "browser_extension_not_paired_text";
        return { text, action: upgrading ? VERIFY : PAIR, phone: !upgrading };
      }
      case "unconfirmed":
        // Asked in the app only once the user starts it here (protocol §8).
        switch (status.confirmation.phase) {
          case "starting":
            return { progress: true };
          case "confirm":
            return { text: "browser_extension_confirm_code_text" };
          default:
            return { text: "browser_extension_unconfirmed_text", action: CONFIRM };
        }
      case "identity_conflict":
        return { text: "browser_extension_identity_conflict_text", action: RETRY, danger: true };
      case "identity_recovery":
        if (status.otherTransport) {
          return {
            text:
              status.otherTransport === "native"
                ? "browser_extension_identity_other_native"
                : "browser_extension_identity_other_websocket",
            action: { label: "browser_extension_pair_again_button", method: "repair", icon: "refresh" },
            danger: true,
          };
        }
        return {
          text:
            status.damage === "pin"
              ? "browser_extension_identity_bad_pin"
              : status.damage === "static_key"
                ? "browser_extension_identity_bad_key"
                : "browser_extension_identity_missing_text",
          action: {
            label: status.damage === "pin" ? "browser_extension_pair_again_button" : "browser_extension_identity_reset",
            method: "repair",
            icon: "refresh",
          },
          danger: true,
        };
      case "pinned_key_mismatch":
        if (status.provisional)
          return { text: "browser_extension_provisional_key_mismatch_text", action: RETRY, danger: true };
        return {
          text: "browser_extension_key_mismatch_text",
          action: { label: "browser_extension_pair_again_button", method: "repair", icon: "refresh" },
          danger: true,
        };
      case "locked":
        return status.unlocking
          ? { text: "browser_extension_unlock_pending_text", progress: true }
          : {
              text: "browser_extension_locked_text",
              action: { label: "unlock_button_unlock", method: "unlock", icon: "lock_open" },
            };
      case "unlocked":
        return {};
    }
  }

  // Keep the disclosure open across automatic reconnects.
  let detailsOpen = $state(false);
  const view = $derived(content(status));
  /** The code comparison of a pairing, or of the confirmation of a new run. */
  const codeProgress = $derived(
    status.kind === "not_paired" ? status.pairing : status.kind === "unconfirmed" ? status.confirmation : null,
  );
  const loading = $derived(status.kind === "starting" || status.kind === "connecting");
  const startPhone = $derived(view.phone ? start : undefined);
  /**
   * Any status but a working connection offers the connection choice, so that
   * a change which fails can be undone in place. Except while the app asks the
   * user: a change would end that.
   */
  const offersConnection = $derived(
    !import.meta.env.SAFARI &&
      status.kind !== "locked" &&
      codeProgress?.phase !== "starting" &&
      codeProgress?.phase !== "confirm",
  );
  // Loading keeps the choice as it was: each change and reconnect passes through
  // it. Otherwise it's offered late, or it would flash as a working popup opens.
  let showConnection = $state(false);
  $effect(() => {
    if (!loading) {
      showConnection = offersConnection;
      return;
    }
    const timer = setTimeout(() => (showConnection = offersConnection), SLOW_LOADING_MS);
    return () => clearTimeout(timer);
  });
  // The background reconnects when the same preference changes on either page.
  const storage = browser.storage.local as unknown as ObservableStorageArea;
  const store = new OptionsStore(storage);
  let options = $state.raw<ExtensionOptions | null>(null);
  $effect(() => {
    if (showConnection) return watchOptions(storage, (next) => (options = next));
    options = null;
  });

  const code = $derived(codeProgress?.phase === "confirm" ? codeProgress.code : null);
  const title = $derived(code !== null ? t("browser_extension_pairing_code_title") : statusTitle(status));
  // An error the background keeps in the status, or one of the last call.
  const shownError = $derived.by(() => {
    if (codeProgress?.phase === "failed") {
      if (status.kind === "not_paired") {
        if (codeProgress.error === "vault_locked") return null;
        if (status.upgrading && codeProgress.error === "pairing_mismatch")
          return t("browser_extension_verify_pairing_mismatch");
      }
      return errorText(codeProgress.error);
    }
    if (status.kind === "locked" && status.error !== undefined) return errorText(status.error);
    return error?.revision === statusRevision ? error.text : null;
  });

  async function run(method: CallMethod, kind: keyof typeof busy = "action") {
    const revision = statusRevision;
    busy[kind] = true;
    error = null;
    try {
      await client.call(method, {});
    } catch (failure) {
      error = { revision, text: errorText(callErrorCode(failure)) };
    } finally {
      busy[kind] = false;
    }
  }
</script>

<section class="status">
  {#if view.progress && !view.text}
    <div class="column">
      <LoadingIndicator label={t("loading")} />
    </div>
  {:else}
    <div class="column">
      {#if view.danger}
        <span class="tile danger"><Icon name="warning_amber" size={32} /></span>
      {:else if view.progress}
        <LoadingIndicator label={t("loading")} size={56} />
      {:else}
        <Logo size={56} />
        <Wordmark class="title-large brand" />
      {/if}
      <h1 class="headline-small">{choice ? t("browser_extension_phone_setup_title") : title}</h1>
      {#if code !== null}
        <div class="code" aria-live="polite">
          <Code {code} class="headline-small" />
        </div>
      {/if}
      {#if view.text}
        <p class="message body-medium">
          {choice ? t("browser_extension_phone_setup_text") : messageText(view.text)}
          {#if view.textDocs}
            <a href={DOCS_URL} target="_blank" rel="noreferrer"
              >{t("learn_more")} <Icon name="open_in_new" size={14} /></a
            >
          {/if}
        </p>
      {/if}
      {#if status.report && !choice}
        {#key status.report}
          <ErrorDetails report={status.report} bind:open={detailsOpen} />
        {/key}
      {/if}
      {#if shownError}
        <p class="banner" role="alert"><Icon name="error_outline" />{shownError}</p>
      {/if}
      {#if view.compare}
        <div class="actions">
          <button class="btn btn-filled" disabled={busy.compare} onclick={() => run("pair_confirm", "compare")}>
            <Icon name="check" />
            {t("browser_extension_pairing_code_match_button")}
          </button>
          <button class="btn btn-tonal" disabled={busy.compare} onclick={() => run("pair_reject", "compare")}>
            <Icon name="close" />
            {t("browser_extension_pairing_code_mismatch_button")}
          </button>
        </div>
      {/if}
      {#if view.action || view.docs || startPhone}
        <div class="actions">
          {#if view.action}
            <button class="btn btn-filled" disabled={busy.action} onclick={() => run(view.action!.method)}>
              <Icon name={view.action.icon} />
              {t(view.action.label)}
            </button>
          {/if}
          {#if startPhone && choice}
            <button class="btn btn-tonal use-phone" onclick={startPhone}
              ><Icon name="smartphone" />{t("browser_extension_phone_use_button")}</button
            >
          {:else if startPhone}
            <PhoneLauncher start={startPhone} />
          {/if}
          {#if view.docs}
            <a class="btn btn-text" href={DOCS_URL} target="_blank" rel="noreferrer">
              {t("learn_more")}
              <Icon name="open_in_new" />
            </a>
          {/if}
        </div>
      {/if}
    </div>
  {/if}
</section>

{#if showConnection && options}
  <label class="connection label-large">
    <Icon name="link" size={20} />
    <span>{t("browser_extension_options_connection_title")}</span>
    <ConnectionSelect {store} {options} flat />
  </label>
{/if}

<style>
  .status {
    display: flex;
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    padding: 24px 16px;
  }

  /* Centered, and scrolls from its top when taller than the popup. */
  .column {
    display: flex;
    flex-direction: column;
    align-items: center;
    width: 100%;
    min-width: 0;
    max-width: 320px;
    margin: auto;
    text-align: center;
  }

  .column :global(.brand) {
    margin-top: 12px;
  }

  .tile {
    display: flex;
    align-items: center;
    justify-content: center;
    width: 56px;
    height: 56px;
    border-radius: var(--shape-lg);
  }

  .danger {
    background: var(--error-container);
    color: var(--error);
  }

  h1 {
    margin: 24px 0 0;
    text-wrap: balance;
  }

  .code {
    margin-top: 16px;
    padding: 12px 24px;
    border-radius: var(--shape-full);
    background: var(--surface-container-high);
  }

  .message {
    margin: 8px 0 0;
    color: var(--on-surface-variant);
    text-wrap: pretty;
  }

  .code + .message {
    margin-top: 16px;
  }

  .message:has(a) {
    text-wrap: balance;
  }

  .message a {
    display: inline-flex;
    align-items: center;
    gap: 3px;
    text-underline-offset: 2px;
  }

  .connection {
    display: flex;
    flex-shrink: 0;
    align-items: center;
    gap: 8px;
    padding-block: 8px;
    padding-inline: 20px 12px;
    border-top: 1px solid var(--outline-variant);
    color: var(--on-surface-variant);
  }

  /* Firefox's overflow panel can be much narrower than the toolbar popup. */
  @media (max-width: 360px) {
    .connection > span {
      display: none;
    }
  }

  .banner {
    width: 100%;
    margin-top: 16px;
    text-align: start;
  }

  .use-phone {
    max-width: 100%;
    height: auto;
    min-height: var(--btn-height);
    white-space: normal;
    overflow-wrap: anywhere;
  }

  .actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: center;
    gap: 8px;
    margin-top: 24px;
  }
</style>
