<!-- The compact favorites row, expanded grid, and search from a new tab.
     Vault keys this component by query, so a late page never replaces another search. -->
<script lang="ts">
  import { onMount, tick, untrack } from "svelte";
  import { browser, type PublicPath } from "wxt/browser";
  import { siteIconSource, siteIconUrl } from "../../src/lib/background/siteIcon";
  import { t } from "../../src/lib/i18n";
  import type { LinkPage } from "../../src/lib/protocol/messages";
  import Avatar from "../../src/lib/ui/components/Avatar.svelte";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import LoadingIndicator from "../../src/lib/ui/components/LoadingIndicator.svelte";
  import { destinations, openHandlers, type OpenLink } from "../../src/lib/ui/links";
  import { enter } from "../../src/lib/ui/motion";
  import { callErrorCode, type PopupClient } from "../../src/lib/ui/popupClient";
  import { SEARCH_DELAY_MS } from "../../src/lib/ui/popupSearch";
  import { errorText } from "../../src/lib/ui/statusText";

  interface Props {
    client: PopupClient;
    favorites: LinkPage;
    query: string | null;
    compact: boolean;
    collapsed: boolean;
    toggle: (() => void) | null;
    onopen: OpenLink;
  }
  let { client, favorites, query, compact, collapsed, toggle, onopen }: Props = $props();
  const icons = {
    source: siteIconSource({
      firefox: import.meta.env.FIREFOX,
      permissions: browser.runtime.getManifest().permissions ?? [],
    }),
    getURL: (path: string) => browser.runtime.getURL(path as PublicPath),
  };
  let page = $state.raw<LinkPage | null>(untrack(() => (query === null ? favorites : null)));
  let busy = $state(false);
  let failure = $state<string | null>(null);
  let width = $state(0);
  let grid = $state<HTMLDivElement>();
  let chooser = $state<HTMLDialogElement>();
  let index = $state(0);
  let hovered = $state<number | null>(null);
  const items = $derived(
    (page?.items ?? []).flatMap((item) => {
      const urls = destinations(item);
      const first = urls[0];
      if (!first) return [];
      const origin = first.origin + "/";
      const icon = siteIconUrl({ url: origin, tabUrl: origin }, icons);
      return [{ name: item.name, urls, first, icon, artwork: item.icon }];
    }),
  );
  const selected = $derived(items[index]);
  const preview = $derived(items[hovered ?? index] ?? selected);
  const title = t("home_favorites_label");
  const open = t("browser_extension_open_new_tab");
  const gridEnter = enter({ opacity: 0.2, translate: "0 -8px" }, 180);
  const destinationEnter = enter({ opacity: 0.45 }, 100);
  const chooserEnter = enter({ opacity: 0.15, scale: "0.93" }, 180);

  export function revealGrid() {
    if (grid) gridEnter(grid);
  }

  // Keep the first URL visible immediately. Cancel any previous fade on rapid navigation.
  function destinationChanges(element: HTMLElement) {
    let previous = untrack(() => preview?.first.href);
    $effect(() => {
      const href = preview?.first.href;
      if (href === previous) return;
      previous = href;
      return destinationEnter(element);
    });
  }

  onMount(() => {
    if (query === null) return;
    const timer = setTimeout(() => void load(), SEARCH_DELAY_MS);
    return () => clearTimeout(timer);
  });

  async function load() {
    if (busy) return;
    busy = true;
    failure = null;
    try {
      const result = await client.call("list_links", { offset: page?.items.length ?? 0, ...(query ? { query } : {}) });
      if (result) page = { ...result, items: [...(page?.items ?? []), ...result.items] };
      else failure = errorText("not_supported");
    } catch (e) {
      failure = errorText(callErrorCode(e));
    } finally {
      busy = false;
    }
  }

  async function choose(i: number, trigger: HTMLButtonElement) {
    index = i;
    await tick();
    if (!chooser) return;
    chooser.showModal();
    // Grow from the point on the dialog nearest the link count, also for keyboard activation.
    const from = trigger.getBoundingClientRect();
    const box = chooser.getBoundingClientRect();
    const x = Math.min(box.width, Math.max(0, from.left + from.width / 2 - box.left));
    const y = Math.min(box.height, Math.max(0, from.top + from.height / 2 - box.top));
    chooser.style.transformOrigin = `${x}px ${y}px`;
    chooserEnter(chooser);
  }

  /** Called for the search field and the grid. Never intercept typing in the field. */
  export function keydown(event: KeyboardEvent, field: HTMLInputElement | undefined) {
    const inField = event.target === field;
    if (!selected || !grid || event.altKey || event.metaKey || event.ctrlKey) return;
    if (event.key === "Enter" && inField) {
      event.preventDefault();
      onopen(selected.first);
      return;
    }
    // Avoid reading grid layout while typing in the search field.
    if (event.shiftKey || !event.key.startsWith("Arrow") || !(inField || grid.contains(event.target as Node))) return;
    const style = getComputedStyle(grid);
    const columns = style.gridTemplateColumns.split(" ").length;
    const direction = style.direction === "rtl" ? -1 : 1;
    let step: number;
    switch (event.key) {
      case "ArrowUp":
        if (!inField && index < columns) {
          event.preventDefault();
          hovered = null;
          field?.focus();
          return;
        }
        step = -columns;
        break;
      case "ArrowDown":
        step = columns;
        break;
      case "ArrowLeft":
        if (inField) return;
        step = -direction;
        break;
      case "ArrowRight":
        if (inField) return;
        step = direction;
        break;
      default:
        return;
    }
    event.preventDefault();
    hovered = null;
    index = Math.min(items.length - 1, Math.max(0, inField && !query ? index : index + step));
    const button = grid.querySelectorAll<HTMLButtonElement>(".launch")[index];
    if (query && inField) button?.scrollIntoView({ block: "nearest" });
    else button?.focus();
  }
</script>

{#snippet heading()}
  <Icon name="star" size={18} class="favorite" />
  <span>{title}</span>
  {#if page && !page.truncated}<span class="body-small">{items.length}</span>{/if}
  {#if toggle}<Icon name="expand_more" size={18} class="chevron" />{/if}
{/snippet}

{#if !query && (items.length || !compact)}
  <div class={["heading-slot", { compact, collapsed }]} inert={collapsed}>
    <div class="heading-clip">
      <div class="heading">
        {#if toggle}
          <button class="label-large state-layer" aria-expanded={!compact} onclick={toggle}>{@render heading()}</button>
        {:else}
          <div class="label-large">{@render heading()}</div>
        {/if}
        {#if compact}
          <div class="strip" bind:clientWidth={width}>
            {#each items.slice(0, Math.min(10, Math.floor(width / 43))) as item, i (i)}
              <button
                class="icon-btn"
                title={item.name + " · " + item.first.href}
                aria-label={open + " · " + item.name + " · " + item.first.host}
                {...openHandlers(item.first, onopen)}
              >
                <Avatar name={item.name} icon={item.icon} artwork={item.artwork} size={30} />
              </button>
            {/each}
          </div>
        {/if}
      </div>
    </div>
  </div>
{/if}

{#if !compact}
  <div class="scroll">
    {#if failure}
      <p class="banner" role="alert">{failure}<button class="btn" onclick={() => void load()}>{t("retry")}</button></p>
    {:else if !page}
      <LoadingIndicator label={t("loading")} />
    {:else if !items.length}
      <p class="empty body-medium">{t(query ? "browser_extension_search_empty" : "browser_extension_no_favorites")}</p>
    {/if}
    <div class={["grid", query ? "results" : "cards"]} bind:this={grid}>
      {#each items as item, i (i)}
        <div class={["tile", { selected: i === index }]}>
          <button
            class="launch state-layer"
            title={open + " · " + item.first.href}
            aria-label={open + " · " + item.name + " · " + item.first.href}
            onfocus={() => {
              index = i;
              hovered = null;
            }}
            onpointermove={() => (hovered = i)}
            onpointerleave={() => (hovered = null)}
            {...openHandlers(item.first, onopen)}
          >
            <Avatar name={item.name} icon={item.icon} artwork={item.artwork} size={query ? 40 : 32} />
            <span class="text">
              <span class={query ? "label-large" : "title-small"}>{item.name}</span>
              <span dir="ltr" class="body-small">{query ? item.first.href : item.first.host}</span>
            </span>
            {#if query}<Icon name="open_in_new" size={18} />{/if}
          </button>
          {#if item.urls.length > 1}
            <button
              class="count body-small state-layer"
              aria-label={t("linked_uris") + " · " + item.name}
              title={t("linked_uris")}
              onclick={(event) => void choose(i, event.currentTarget)}
            >
              <Icon name="link" size={16} />{item.urls.length}
            </button>
          {/if}
        </div>
      {/each}
    </div>
    {#if page?.truncated && !failure}
      <button class="btn more" disabled={busy} onclick={() => void load()}>{t("browser_extension_more_links")}</button>
    {/if}
  </div>
  {#if selected && preview}
    <div class="action-strip">
      <Icon name="link" size={18} />
      <span class="destination body-small" dir="ltr" title={preview.first.href} {@attach destinationChanges}
        >{preview.first.href}</span
      >
      <button class="action-badge state-layer" {...openHandlers(selected.first, onopen)}
        ><Icon name="open_in_new" size={16} />{open} ↵</button
      >
    </div>
  {/if}
  <dialog bind:this={chooser} aria-label={t("linked_uris")}>
    {#if selected}
      <div class="dialog-header title-medium">
        {selected.name}<button class="icon-btn" aria-label={t("close")} onclick={() => chooser?.close()}
          ><Icon name="close" /></button
        >
      </div>
      <div class="group">
        {#each selected.urls as url (url.href)}
          <button class="row" title={open} {...openHandlers(url, onopen)}>
            <span dir="ltr">{url.href}</span><Icon name="open_in_new" size={18} />
          </button>
        {/each}
      </div>
    {/if}
  </dialog>
{/if}

<style>
  /* Let the row keep its natural height as labels wrap. The divider follows its bottom edge. */
  .heading-slot {
    display: grid;
    grid-template-rows: 1fr;
    flex-shrink: 0;
    border-bottom: 1px solid transparent;
    transition: grid-template-rows 180ms var(--ease-emphasized-decelerate);
  }
  .heading-slot.compact {
    border-bottom-color: color-mix(in srgb, var(--outline) 22%, transparent);
  }
  .heading-slot.collapsed {
    grid-template-rows: 0fr;
    transition: grid-template-rows var(--duration-short) var(--ease-standard);
  }
  .heading-clip {
    min-height: 0;
    overflow: hidden;
  }
  .heading,
  .heading .label-large,
  .strip,
  .count,
  .dialog-header {
    display: flex;
    align-items: center;
  }
  .heading {
    /* Keep the toggle centered at the same height with or without the 40px icon buttons. */
    min-height: 40px;
    gap: 8px;
    padding-inline: 12px;
    transition:
      opacity 120ms ease-out 35ms,
      translate 180ms var(--ease-emphasized-decelerate);
  }
  .collapsed .heading {
    opacity: 0;
    translate: 0 -6px;
    transition:
      opacity 75ms ease-out,
      translate var(--duration-short) var(--ease-standard);
  }
  .heading .label-large {
    padding: 6px;
    gap: 6px;
    min-height: 36px;
    border-radius: var(--shape-sm);
  }
  .heading :global(.favorite) {
    color: light-dark(#8c5912, #ffce78);
  }
  .heading :global(.chevron) {
    transition: transform 180ms var(--ease-standard);
  }
  .heading-slot:not(.compact) :global(.chevron) {
    transform: rotate(180deg);
  }
  .strip {
    flex: 1;
    min-width: 0;
    gap: clamp(0px, 0.5vw, 3px);
  }
  .dialog-header button {
    margin-inline-start: auto;
  }
  .scroll {
    flex: 1;
    min-height: 0;
    overflow: auto;
    padding: 4px 12px;
  }
  .grid {
    display: grid;
  }
  .tile {
    position: relative;
    min-width: 0;
    border-radius: var(--shape-lg);
  }
  .tile.selected {
    background: var(--secondary-container);
    color: var(--on-secondary-container);
  }
  .launch {
    display: flex;
    gap: 12px;
    width: 100%;
    border-radius: inherit;
    text-align: start;
  }
  .launch:focus-visible {
    outline-offset: -3px;
  }
  .text {
    min-width: 0;
  }
  .text span,
  .destination {
    display: block;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .body-small {
    color: color-mix(in srgb, currentColor 74%, transparent);
  }
  .count {
    position: absolute;
    gap: 2px;
    border-radius: var(--shape-sm);
  }
  /* Compose GridCard: the icon and link count above a bottom-aligned title and host. */
  .cards {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 8px;
  }
  @media (max-width: 519px) {
    .cards {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }
  }
  .cards .tile:not(.selected) {
    background: color-mix(in srgb, var(--surface-tint) 5%, transparent);
  }
  @media (prefers-reduced-motion: no-preference) {
    .cards .tile {
      transition:
        background-color 120ms var(--ease-standard),
        color 120ms var(--ease-standard),
        scale 90ms var(--ease-standard);
    }
    .cards .tile:has(.launch:active) {
      scale: 0.98;
    }
    dialog::backdrop {
      transition: background-color var(--duration-short) var(--ease-standard);
    }
    @starting-style {
      dialog[open]::backdrop {
        background-color: transparent;
      }
    }
  }
  .cards .launch {
    flex-direction: column;
    align-items: flex-start;
    justify-content: space-between;
    height: 100%;
    min-height: 104px;
    padding: 12px;
  }
  .cards .text {
    width: 100%;
  }
  .cards .count {
    inset-block-start: 6px;
    inset-inline-end: 6px;
    justify-content: center;
    min-width: 40px;
    min-height: 32px;
  }
  .results {
    grid-template-columns: 1fr;
    gap: 6px;
    padding-bottom: 4px;
  }
  .results .launch {
    align-items: center;
    height: 60px;
    padding: 0 12px;
  }
  .results .text,
  .destination {
    flex: 1;
  }
  .results .count {
    inset-block-start: 16px;
    inset-inline-end: 40px;
    padding: 5px 4px;
  }
  .results .tile:has(.count) .text {
    margin-inline-end: 40px;
  }
  .empty {
    text-align: center;
    margin: 40px 16px;
  }
  .more {
    margin: 8px auto;
    display: flex;
  }
  .action-strip {
    align-items: center;
    padding-inline-start: 16px;
  }
  .action-badge {
    background: var(--primary);
    color: var(--on-primary);
  }
  dialog {
    border: 0;
    border-radius: var(--shape-lg);
    padding: 16px;
    width: min(380px, 92%);
    background: var(--surface);
    color: var(--on-surface);
  }
  dialog::backdrop {
    background: rgb(0 0 0 / 0.45);
  }
  .dialog-header {
    margin-bottom: 10px;
    overflow-wrap: anywhere;
  }
  dialog .row {
    min-height: 44px;
    justify-content: space-between;
    overflow-wrap: anywhere;
  }
</style>
