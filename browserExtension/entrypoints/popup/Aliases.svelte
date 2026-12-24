<script lang="ts">
  import type { AliasOptions } from "../../src/lib/background/api";
  import { t } from "../../src/lib/i18n";
  import AliasProviderIcon from "../../src/lib/ui/components/AliasProviderIcon.svelte";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import LoadingIndicator from "../../src/lib/ui/components/LoadingIndicator.svelte";
  import { callErrorCode, type PopupClient } from "../../src/lib/ui/popupClient";
  import { errorText } from "../../src/lib/ui/statusText";

  interface Props {
    client: PopupClient;
    tabId: number;
    origin: string;
    oncopied: () => void;
  }

  let { client, tabId, origin, oncopied }: Props = $props();
  let options = $state.raw<AliasOptions | null>(null);
  let selected = $state("");
  let busy = $state(false);
  let error = $state<string | null>(null);

  $effect(() => {
    let live = true;
    options = null;
    error = null;
    void client.call("alias_options", { tabId, origin }).then(
      (result) => {
        if (!live) return;
        options = result;
        selected = result.providers[0]?.handle ?? "";
      },
      (failure: unknown) => {
        if (live) error = errorText(callErrorCode(failure));
      },
    );
    return () => {
      live = false;
    };
  });

  $effect(() => {
    const recent = options?.recent;
    if (!recent) return;
    const timer = setTimeout(
      () => {
        if (options?.recent === recent) options = { ...options, recent: null };
      },
      Math.max(0, recent.expires - Date.now()),
    );
    return () => clearTimeout(timer);
  });

  async function create() {
    if (busy || options === null || !selected) return;
    const initial = options;
    busy = true;
    error = null;
    try {
      const { copied, ...recent } = await client.call("create_alias", { tabId, origin, handle: selected });
      if (options?.providers !== initial.providers) return;
      options = { ...initial, recent };
      if (copied) oncopied();
      else error = errorText("unknown");
    } catch (failure) {
      error = errorText(callErrorCode(failure));
    } finally {
      busy = false;
    }
  }

  async function copy() {
    const recent = options?.recent;
    if (!recent || Date.now() >= recent.expires) return;
    try {
      await navigator.clipboard.writeText(recent.alias);
      error = null;
      oncopied();
    } catch (failure) {
      error = errorText(callErrorCode(failure));
    }
  }
</script>

<div class="aliases">
  <header>
    <span class="tile"><Icon name="email" /></span>
    <h2 class="title-large">{t("browser_extension_alias_create")}</h2>
  </header>
  {#if options}
    {#if options.recent}
      <button
        class="row recent"
        disabled={busy}
        onclick={() => void copy()}
        title={t("copy")}
        aria-label={t("copy")}
        aria-describedby="recent-alias"
      >
        <span class="row-content" id="recent-alias">
          <span class="label-medium">{t("browser_extension_alias_recent")}</span>
          <span class="address body-large" dir="ltr">{options.recent.alias}</span>
        </span>
        <Icon name="content_copy" />
      </button>
    {/if}
    {#if options.providers.length === 0}
      <div class="setup body-medium medium">
        <Icon name="info" />
        <strong>{t("browser_extension_alias_empty")}</strong>
        <p>{t("browser_extension_alias_setup")}</p>
      </div>
    {:else}
      <div role="radiogroup" aria-label={t("browser_extension_alias_providers")}>
        {#if options.recent}
          <h3 class="section-header">{t("browser_extension_alias_providers")}</h3>
        {/if}
        <div class="group">
          {#each options.providers as item (item.handle)}
            <label class="row" aria-disabled={busy}>
              <AliasProviderIcon provider={item.service} />
              <span class="row-content">
                <span class="row-title">{item.name}</span>
                {#if item.service !== item.name}<span class="row-text">{item.service}</span>{/if}
              </span>
              <input type="radio" name="provider" bind:group={selected} value={item.handle} disabled={busy} />
            </label>
          {/each}
        </div>
      </div>
      {#if options.privateWindow}<p class="note body-small">{t("browser_extension_alias_private")}</p>{/if}
      <button class="btn btn-filled" disabled={busy || !selected} onclick={() => void create()}>
        {#if busy}<LoadingIndicator size={18} contained={false} label={t("loading")} />{:else}<Icon name="email" />{/if}
        {t(busy ? "browser_extension_alias_creating" : "browser_extension_alias_copy")}
      </button>
    {/if}
  {:else if !error}
    <LoadingIndicator label={t("loading")} />
  {/if}
  {#if error}<p class="banner" role="alert"><Icon name="error_outline" />{error}</p>{/if}
</div>

<style>
  .aliases {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  header {
    display: flex;
    align-items: center;
    gap: 16px;
  }

  .tile {
    display: grid;
    place-items: center;
    flex-shrink: 0;
    width: 48px;
    height: 48px;
    border-radius: var(--shape-lg);
    background: var(--primary-container);
    color: var(--on-primary-container);
  }

  h2,
  p {
    margin: 0;
  }

  .section-header {
    padding: 4px 16px 8px;
  }

  .setup {
    display: flex;
    flex-direction: column;
    gap: 16px;
    margin-top: 20px;
  }

  .note {
    color: var(--on-surface-variant);
  }

  .row {
    min-height: 52px;
    padding: 8px 16px;
  }

  .row-title,
  .row-text,
  h2 {
    white-space: normal;
    overflow-wrap: anywhere;
  }

  .row:has(:checked) {
    background: var(--secondary-container);
    color: var(--on-secondary-container);
  }

  .row:has(:checked) .row-text {
    color: inherit;
  }

  .recent {
    background: var(--surface-container-high);
    color: var(--on-surface-variant);
  }

  .address {
    overflow-wrap: anywhere;
    color: var(--on-surface);
  }

  input {
    margin: 0;
    width: 20px;
    height: 20px;
    flex-shrink: 0;
    cursor: inherit;
    accent-color: var(--primary);
  }

  @media (forced-colors: none) {
    input {
      appearance: none;
      border: 2px solid var(--outline);
      border-radius: 50%;
      padding: 3px;
    }

    input:checked {
      border-color: var(--primary);
      background: var(--primary) content-box;
    }
  }

  .btn {
    overflow-wrap: anywhere;
    white-space: normal;
    height: auto;
    min-height: 40px;
    padding-block: 8px;
    text-align: center;
  }
</style>
