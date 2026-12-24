<script lang="ts">
  import { t } from "../../src/lib/i18n";
  import type { MenuPhoneStatus } from "../../src/lib/page/messages";
  import { isolated, phoneTimer } from "../../src/lib/ui/phone";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import Logo from "../../src/lib/ui/components/Logo.svelte";
  import Wordmark from "../../src/lib/ui/components/Wordmark.svelte";
  import LoadingIndicator from "../../src/lib/ui/components/LoadingIndicator.svelte";

  interface Props {
    status: MenuPhoneStatus;
    origin?: string;
    centered: boolean;
    fill: () => void;
    end: () => void;
  }
  let { status, origin, centered, fill, end }: Props = $props();
  const pending = $derived(status.stage === "pending");
  const title = $derived(
    t(pending ? "browser_extension_phone_pending_title" : "browser_extension_phone_connected_title"),
  );
</script>

<section class:centered class:strip={!centered}>
  {#if centered}
    <Logo size={56} /><Wordmark />
    <h1 class="headline-small" aria-live="polite">{title}</h1>
    {#if pending}<p class="body-medium">{t("browser_extension_phone_pending_text")}</p>
    {:else if origin}<p class="body-medium">{t("browser_extension_phone_fill_site_text", isolated(origin))}</p>{/if}
  {:else}
    {#if pending}<LoadingIndicator label={t("browser_extension_phone_pending_text")} size={32} />
    {:else}<span class="tile"><Icon name="smartphone" size={20} /></span>{/if}
  {/if}
  <div class="info">
    {#if !centered}<div class="title-small" role="status">{title}</div>{/if}
    {#if !pending && origin}<p class="body-small">{t("browser_extension_phone_url_note")}</p>{/if}
    {#if !pending && !origin}<p class="body-small">{t("browser_extension_phone_no_page_text")}</p>{/if}
    {#if centered && pending}<div class="linear-progress"></div>{/if}
    <p class="timer body-small"><Icon name="schedule" size={16} />{phoneTimer(status.seconds, status.deadline)}</p>
  </div>
  <div class="actions">
    {#if !pending && origin}
      <button class="btn btn-filled" class:btn-xs={!centered} onclick={fill}>
        <Icon name="smartphone" />{t("phone_share_fill")}
      </button>
    {/if}
    <button class="btn btn-text" class:btn-xs={!centered} onclick={end}>{t("phone_share_end_access_button")}</button>
  </div>
</section>

<style>
  section,
  .actions,
  .timer,
  .tile {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  section {
    overflow-wrap: anywhere;
  }
  .centered {
    flex: 1;
    min-height: 0;
    overflow: auto;
    flex-direction: column;
    padding: 24px 16px;
    text-align: center;
  }
  .centered > :global(:first-child) {
    margin-block-start: auto;
    flex-shrink: 0;
  }
  .centered .actions {
    margin-top: 16px;
    margin-bottom: auto;
  }
  .centered p {
    max-width: 360px;
  }
  .centered .timer {
    font: var(--type-label-large);
    font-variant-numeric: tabular-nums;
    justify-content: center;
  }
  h1 {
    margin: 16px 0 0;
  }
  p {
    margin: 0;
    color: var(--on-surface-variant);
  }
  .timer {
    gap: 5px;
    font-variant-numeric: tabular-nums;
  }
  .linear-progress {
    margin: 4px 0 12px;
  }
  .actions {
    flex-wrap: wrap;
    justify-content: center;
  }
  .btn {
    white-space: normal;
    height: auto;
    min-height: var(--btn-height);
    flex-shrink: 1;
  }
  .strip {
    padding: 6px 12px;
    background: var(--surface-container-low);
    border-block-start: 1px solid var(--surface-container-highest);
  }
  .strip .info {
    flex: 1;
    min-width: 130px;
  }
  .tile {
    height: 32px;
    flex: 0 0 32px;
    justify-content: center;
    border-radius: var(--shape-sm);
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
</style>
