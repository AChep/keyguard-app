<script lang="ts">
  import { onMount } from "svelte";
  import { t } from "../../src/lib/i18n";
  import type { MenuPhoneStatus } from "../../src/lib/page/messages";
  import Snackbar from "../../src/lib/ui/components/Snackbar.svelte";
  import { browser, type Browser } from "wxt/browser";
  import type { ExtensionStatus } from "../../src/lib/background/api";
  import { PopupClient } from "../../src/lib/ui/popupClient";
  import PhoneAccess from "./PhoneAccess.svelte";
  import SiteAccessBanner from "./SiteAccessBanner.svelte";
  import StatusView from "./StatusView.svelte";
  import Vault from "./Vault.svelte";

  let status = $state.raw<ExtensionStatus>({ kind: "starting" });
  // A call's error belongs to the status screen that started it.
  let statusRevision = $state(0);
  // The active tab: undefined until the query answers, null for none.
  let tabId = $state<number | null | undefined>();
  // Its URL, which opening the popup lets it read (activeTab), kept current as
  // the tab navigates: the banner asks for the site it shows.
  let tabUrl = $state<string | undefined>();
  let footerHeight = $state(0);

  let privateTab = $state(true);
  let phonePort: Browser.runtime.Port | undefined;
  let phone = $state.raw<MenuPhoneStatus | null>(null);
  let snackbar = $state<Snackbar>();
  let navigation = $state(0);
  const origin = $derived(tabUrl?.startsWith("https://") ? new URL(tabUrl).origin : undefined);
  const active = $derived(!privateTab && phone && phone.stage !== "setup" ? phone : null);
  const start = $derived(!privateTab && phone?.stage === "setup" ? () => phonePort?.postMessage("start") : undefined);
  const unpaired = $derived(
    status.kind === "not_paired" && status.pairing.phase === "idle" && !status.upgrading && !status.webSocket,
  );
  onMount(() => {
    const port = browser.runtime.connect({ name: "phone" });
    phonePort = port;
    port.onMessage.addListener(
      (event: MenuPhoneStatus | { kind: "phone_result"; tabId: number; origin: string; filled: boolean }) => {
        if ("kind" in event) {
          if (event.tabId === tabId && event.origin === origin)
            snackbar?.show(
              t(event.filled ? "browser_extension_phone_filled_title" : "browser_extension_phone_fill_error"),
            );
        } else phone = event;
      },
    );
    port.onDisconnect.addListener(() => {
      phone = null;
    });
    return () => port.disconnect();
  });

  const client = new PopupClient((next) => {
    if (status.kind !== next.kind) statusRevision++;
    status = next;
  });

  void browser.tabs.query({ active: true, currentWindow: true }).then(([tab]) => {
    privateTab = !!tab?.incognito;
    tabId = tab?.id ?? null;
    tabUrl = tab?.url;
  });

  $effect(() => {
    const onUpdated = (id: number, change: Browser.tabs.OnUpdatedInfo) => {
      if (id !== tabId) return;
      if (change.status === "loading" || change.url !== undefined) navigation++;
      if (change.url !== undefined) tabUrl = change.url;
    };
    browser.tabs.onUpdated.addListener(onUpdated);
    return () => browser.tabs.onUpdated.removeListener(onUpdated);
  });
</script>

{#snippet connected(state: MenuPhoneStatus)}
  <PhoneAccess
    status={state}
    {origin}
    centered={unpaired}
    fill={() => phonePort?.postMessage({ fill: tabId, origin })}
    end={() => phonePort?.postMessage("end")}
  />
{/snippet}

<!-- The snackbar, fixed to the window, stays above the footer. -->
<div class="shell" style:--popup-footer="{footerHeight}px">
  {#if active && unpaired}
    {@render connected(active)}
  {:else if status.kind === "unlocked"}
    <Vault {client} {tabId} {start} />
  {:else}
    <StatusView {client} {status} {statusRevision} {start} choice={unpaired && !!start} />
  {/if}
  <div class="footer" bind:clientHeight={footerHeight}>
    {#if active && !unpaired}{@render connected(active)}{/if}
    <SiteAccessBanner url={tabUrl} />
  </div>
  {#key navigation}<Snackbar bind:this={snackbar} />{/key}
</div>

<style>
  /* Fills the viewport: see style.css. */
  .shell {
    --snackbar-bottom: calc(16px + var(--popup-footer, 0px));
    position: fixed;
    inset: 0;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    background: var(--surface);
  }

  .footer {
    flex-shrink: 0;
  }
</style>
