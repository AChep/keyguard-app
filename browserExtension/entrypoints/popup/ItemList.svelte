<!--
  The list pane, as the app's Quick search: cards and logins as options of a listbox
  that the search field controls (Vault.svelte), or skeleton rows, or an empty
  state. The page's suggested logins follow the
  matched ones in a group of the same listbox, under their own header. The
  rows take no focus: a press selects one and leaves focus in the field.
-->
<script module lang="ts">
  import type { IconName } from "../../src/lib/ui/icons";
  import type { Item, LoginItem } from "../../src/lib/ui/popupItems";

  export type ListView =
    | { kind: "loading" }
    | { kind: "error"; text: string }
    | { kind: "empty"; icon: IconName; text: string }
    | {
        kind: "items";
        items: Item[];
        cardCount: number;
        identityCount: number;
        note: string | null;
        /** The index of the first suggested login, which the "Suggested" header precedes; `null` for none. */
        suggested: number | null;
      };

  /** The id of the option at [index] of the listbox [listboxId]. */
  export const optionId = (listboxId: string, index: number) => `${listboxId}-${index}`;
</script>

<script lang="ts">
  import { sectionLabel } from "../../src/lib/ui/identityLabels";
  import { t } from "../../src/lib/i18n";
  import { firstDestination, type OpenLink } from "../../src/lib/ui/links";
  import OpenLinkButton from "../../src/lib/ui/components/OpenLink.svelte";
  import Avatar from "../../src/lib/ui/components/Avatar.svelte";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import { itemMarkers } from "../../src/lib/ui/itemDetails";

  const SKELETON_ROWS = 5;

  interface Props {
    view: ListView;
    listboxId: string;
    selected: number;
    /** The handle of the login filled last on the tab. */
    last: string | null;
    iconOf: (item: LoginItem) => string | null;
    onopen: OpenLink;
    onpick: (item: Item) => void;
  }

  let { view, listboxId, selected, last, iconOf, onopen, onpick }: Props = $props();
</script>

{#snippet row(item: Item, index: number)}
  {@const url = item.kind === "login" ? firstDestination(item) : undefined}
  <div class="entry" role="presentation">
    <!-- A press selects without taking focus from the search field. -->
    <div
      class="row"
      role="option"
      id={optionId(listboxId, index)}
      aria-selected={index === selected}
      tabindex="-1"
      onmousedown={(event) => {
        if (event.button !== 0) return;
        event.preventDefault();
        onpick(item);
      }}
    >
      {#if item.kind === "identity"}
        <Avatar name={item.name} size={36}
          ><span class="card-icon"><Icon name="person_outline" size={20} /></span></Avatar
        >
        <div class="row-content">
          <bdi class="row-title">{item.name}</bdi>
          <span class="row-text"
            >{sectionLabel(item.mode)}{#if item.details?.account}
              · <bdi>{item.details.account}</bdi>{/if}</span
          >
        </div>
      {:else if item.kind === "card"}
        <Avatar name={item.name} artwork={item.icon} size={36}
          ><span class="card-icon"><Icon name="credit_card" size={20} /></span></Avatar
        >
        <div class="row-content">
          <bdi class="row-title">{item.name}</bdi>
          <span class="row-text card-number">
            {#if item.brand && item.brand !== item.name}
              <bdi class="brand">{item.brand}</bdi>
            {/if}
            <bdi dir="ltr">•••• {item.last4}</bdi>
          </span>
        </div>
      {:else}
        {@const markers = itemMarkers(item)}
        <Avatar name={item.name} icon={iconOf(item)} artwork={item.icon} />
        <div class="row-content">
          <div class="line">
            <span class="row-title">{item.name}</span>
            {#if markers.length > 0}
              <span class="markers">
                {#each markers as marker (marker.icon)}
                  <span title={marker.label}
                    ><Icon name={marker.icon} size={16} /><span class="sr-only">{marker.label}</span></span
                  >
                {/each}
              </span>
            {/if}
          </div>
          {#if item.username}
            <span class="row-text">{item.username}</span>
          {/if}
          {#if item.handle === last}
            <span class="chip last">{t("browser_extension_last_used")}</span>
          {/if}
        </div>
      {/if}
    </div>
    {#if url}<OpenLinkButton {url} {onopen} />{/if}
  </div>
{/snippet}

{#snippet section(items: Item[], start: number, end: number, label: string | null)}
  {#if start < end}
    <div class="section" role={label ? "group" : "presentation"} aria-label={label}>
      {#if label}<div class="section-header in-list" aria-hidden="true">{label}</div>{/if}
      <div class="group" role="presentation">
        {#each items.slice(start, end) as item, offset (item.handle)}
          {@render row(item, start + offset)}
        {/each}
      </div>
    </div>
  {/if}
{/snippet}

{#if view.kind === "error"}
  <p class="banner" role="alert"><Icon name="error_outline" />{view.text}</p>
{:else if view.kind === "loading"}
  <div class="skeletons" role="progressbar" aria-label={t("loading")}>
    {#each { length: SKELETON_ROWS } as _, index (index)}
      <div class="skeleton skeleton-row"></div>
    {/each}
  </div>
{:else if view.kind === "empty"}
  <div class="empty">
    <Icon name={view.icon} />
    <p class="label-large">{view.text}</p>
  </div>
{/if}

<!-- Always there: the search field's aria-controls names it. -->
<div
  class={["options", { populated: view.kind === "items" }]}
  role="listbox"
  id={listboxId}
  aria-label={t("vault_main_search_placeholder")}
>
  {#if view.kind === "items"}
    {@const split = view.suggested ?? view.items.length}
    {@render section(view.items, 0, view.cardCount, t("browser_extension_cards"))}
    {@const firstLogin = view.cardCount + view.identityCount}
    {@render section(view.items, view.cardCount, firstLogin, t("browser_extension_identities"))}
    {@render section(view.items, firstLogin, split, firstLogin ? t("browser_extension_logins") : null)}
    {@render section(view.items, split, view.items.length, t("autofill_suggested"))}
  {/if}
</div>

{#if view.kind === "items" && view.note !== null}
  <p class="note body-small">{view.note}</p>
{/if}

<style>
  .banner {
    margin: 8px;
  }

  /* Quick search's placeholder: blocks 6px apart, inset as the rows. */
  .skeletons {
    display: flex;
    flex-direction: column;
    gap: 6px;
    padding: 8px;
  }

  .skeleton-row {
    height: 60px;
  }

  /* EmptySearchView: an icon and a label at medium emphasis, centered. */
  .empty {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 8px;
    padding: 48px 24px 24px;
    color: color-mix(in srgb, var(--on-surface) var(--text-medium-alpha), transparent);
    text-align: center;
  }

  .empty p {
    max-width: 196px;
    margin: 0;
    text-wrap: balance;
  }

  .options {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .options.populated {
    padding: 8px;
  }

  /* Section labels sit on the list surface, outside the selectable rows. */
  .section {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .entry {
    display: flex;
    align-items: center;
    padding-inline-end: 4px;
  }
  .entry:has([aria-selected="true"]) {
    background: var(--secondary-container);
    color: var(--on-secondary-container);
  }
  .row {
    flex: 1;
    border-radius: inherit;
    min-height: 60px;
    gap: 9px;
    padding: 8px 4px;
    padding-inline-start: 10px;
  }

  .line {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }

  .line .row-title {
    min-width: 0;
    flex: 1;
  }

  .card-number {
    display: flex;
    gap: 5px;
  }
  .brand {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .markers {
    display: flex;
    flex-shrink: 0;
    gap: 4px;
    color: color-mix(in srgb, currentColor var(--text-medium-alpha), transparent);
  }

  .last {
    align-self: flex-start;
    margin-top: 4px;
  }

  .note {
    margin: 0;
    padding: 0 20px 16px;
    color: color-mix(in srgb, var(--on-surface) var(--text-medium-alpha), transparent);
  }

  .sr-only {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }
</style>
