<script lang="ts">
  import { t } from "../../i18n";
  import type { MenuPhoneStatus, PhonePanelRequest } from "../../page/messages";
  import { phoneTimer } from "../phone";
  import Icon from "./Icon.svelte";

  interface Props {
    status: MenuPhoneStatus;
    origin?: string;
    busy?: boolean;
    onaction: (event: MouseEvent, action: PhonePanelRequest["action"]) => void;
    onclose?: () => void;
  }

  let { status, origin, busy = false, onaction, onclose }: Props = $props();
  const stage = $derived(status.stage);
</script>

<div class="phone">
  <div class="heading">
    <span class="device"><Icon name="smartphone" size={20} /></span>
    <div>
      <h2 class="title-medium" aria-live="polite">
        {t(
          stage === "setup"
            ? "phone_share_fill"
            : stage === "pending"
              ? "browser_extension_phone_pending_title"
              : "browser_extension_phone_connected_title",
        )}
      </h2>
      {#if stage === "setup"}
        <p class="body-small">{t("vault_share_relay_note")}</p>
      {:else}
        <p class="body-small">{phoneTimer(status.seconds, status.deadline)}</p>
      {/if}
    </div>
    {#if onclose}
      <button class="icon-btn" aria-label={t("close")} onclick={onclose}><Icon name="close" /></button>
    {/if}
  </div>
  {#if stage === "setup"}
    <p class="body-medium">{t("browser_extension_phone_inline_setup_text")}</p>
    <button class="btn btn-filled btn-xs" disabled={busy} onclick={(event) => onaction(event, "start")}>
      {t("browser_extension_phone_show_qr_button")}
      <Icon name="open_in_new" size={16} />
    </button>
  {:else}
    <p class="body-medium" dir="ltr">{origin}</p>
    {#if stage === "ready"}
      <p class="body-small">{t("browser_extension_phone_url_note")}</p>
      <button class="btn btn-filled btn-xs" disabled={busy} onclick={(event) => onaction(event, "fill")}>
        {t("phone_share_fill")}
      </button>
    {:else}
      <div class="linear-progress"></div>
      <p class="body-medium" role="status">{t("browser_extension_phone_pending_text")}</p>
    {/if}
    <button class="btn btn-text btn-xs" disabled={busy} onclick={(event) => onaction(event, "end")}>
      {t("phone_share_end_access_button")}
    </button>
  {/if}
</div>

<style>
  .phone {
    display: flex;
    flex-direction: column;
    gap: 12px;
    overflow-wrap: anywhere;
  }

  .phone h2,
  .phone p {
    margin: 0;
  }

  .heading {
    display: flex;
    align-items: center;
    gap: 12px;
  }

  .heading p {
    margin-top: 2px;
    color: var(--on-surface-variant);
    font-variant-numeric: tabular-nums;
  }

  .phone .btn {
    min-height: 32px;
    height: auto;
    white-space: normal;
  }

  .device {
    display: grid;
    place-items: center;
    flex: 0 0 32px;
    height: 32px;
    border-radius: var(--shape-sm);
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .heading .icon-btn {
    margin-inline-start: auto;
  }
</style>
