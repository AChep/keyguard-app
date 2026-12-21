<!--
  The unlocked popup, as the app's Quick search: a search field over a list of
  checkout cards and logins, the details of the selected item,
  with its actions and their shortcuts at the bottom. Below 560px the panes
  stack: the details cover the list, with a back button.
-->
<script lang="ts">
  import PhoneLauncher from "./PhoneLauncher.svelte";
  import { tick, untrack } from "svelte";
  import { MediaQuery } from "svelte/reactivity";
  import { browser } from "wxt/browser";
  import type { PageSuggestions } from "../../src/lib/background/api";
  import { t, tp } from "../../src/lib/i18n";
  import { DEFAULT_OPTIONS, watchOptions, type ObservableStorageArea } from "../../src/lib/options/store";
  import { itemDetailsOf, itemIcon, itemViewOf } from "../../src/lib/page/messages";
  import { SEARCH_QUERY_MAX, searchQuery, type LinkPage } from "../../src/lib/protocol/messages";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import ItemDetail from "../../src/lib/ui/components/ItemDetail.svelte";
  import Snackbar from "../../src/lib/ui/components/Snackbar.svelte";
  import Wordmark from "../../src/lib/ui/components/Wordmark.svelte";
  import type { ItemCopy, UriCopy } from "../../src/lib/ui/itemDetails";
  import { callErrorCode, type PopupClient } from "../../src/lib/ui/popupClient";
  import { moveSelection, popupKey, runsOnMac, type PopupAction } from "../../src/lib/ui/popupKeys";
  import { PopupSearch, type SearchView } from "../../src/lib/ui/popupSearch";
  import { enter } from "../../src/lib/ui/motion";
  import { errorText } from "../../src/lib/ui/statusText";
  import { backgroundClick, firstDestination } from "../../src/lib/ui/links";
  import IdentityDetail from "./IdentityDetail.svelte";
  import {
    PopupCards,
    PopupIdentities,
    emptySuggestions,
    type CardView,
    type IdentityView,
  } from "../../src/lib/ui/popupCards";
  import { itemActions, popupItems, sameItem, type Item, type LoginItem } from "../../src/lib/ui/popupItems";
  import CardDetail from "./CardDetail.svelte";
  import Links from "./Links.svelte";
  import ActionStrip from "./ActionStrip.svelte";
  import { PASSWORD_GENERATOR } from "../../src/lib/ui/features";
  import Aliases from "./Aliases.svelte";
  import Generator from "./Generator.svelte";
  import ItemList, { optionId, type ListView } from "./ItemList.svelte";

  interface Props {
    start?: () => void;
    client: PopupClient;
    /** The active tab: undefined until known, null for none. */
    tabId: number | null | undefined;
  }

  let { client, tabId, start }: Props = $props();

  const LISTBOX_ID = "vault-items";
  /** Matches the layout's media queries below. */
  const NARROW_QUERY = "(max-width: 559px)";
  const mac = runsOnMac();
  /** The details of another item come in. */
  const detailEnter = enter({ opacity: 0, translate: "0 8px" }, 180);
  const returnToLogins = enter({ opacity: 0.2, translate: "0 6px" }, 150);
  /** Narrow: the details slide in over the list; as --duration-long of theme.css. */
  const drillIn = enter({ opacity: 0, translate: "32px 0" }, 300);

  let page = $state.raw<PageSuggestions | null>(null);
  let pageError = $state<string | null>(null);
  let search = $state.raw<SearchView>({ kind: "matches" });
  /** The error of the last action, and the item it was on. */
  let error = $state.raw<{ item: Item; text: string } | null>(null);
  let busy = $state.raw<{ item: Item; action: PopupAction | UriCopy } | null>(null);
  // Late card suggestions must not displace a login the user already selected.
  let picked = $state.raw<{ page: PageSuggestions | null; query: string; item: Item } | null>(null);
  let cards = $state.raw<PopupCards | null>(null);
  let cardView = $state.raw<CardView>(emptySuggestions);
  let identities = $state.raw<PopupIdentities | null>(null);
  let identityView = $state.raw<IdentityView>(emptySuggestions);
  let identitiesEnabled = $state(DEFAULT_OPTIONS.identities);
  let fillError = $state<string | null>(null);
  let generator = $state<"password" | "alias" | null>(null);
  const generatorOpen = $derived(generator !== null);
  const aliasOrigin = $derived(page?.kind === "items" && page.aliases ? page.origin : null);
  /** Whether "New login" runs, and the error of its last run. */
  let creating = $state(false);
  let createError = $state<string | null>(null);
  /** Narrow: the details cover the list. */
  let detailOpen = $state(false);
  const narrow = new MediaQuery(NARROW_QUERY);
  let field = $state<HTMLInputElement | undefined>();
  let snackbar = $state<Snackbar | undefined>();

  // Undefined while loading, null when unavailable.
  let favorites = $state.raw<LinkPage | null>();
  let showFavoritesRow = $state(DEFAULT_OPTIONS.showFavoritesRow);
  let expanded = $state(false);
  let links = $state<Links>();
  let panes = $state<HTMLDivElement>();
  let searchText = $state("");
  const query = $derived(searchQuery(searchText));
  let opening = $state(false);

  const searcher = new PopupSearch({
    search: (query) =>
      typeof tabId === "number" ? client.call("search", { tabId, query }) : Promise.resolve({ kind: "unsupported" }),
    onView: (view) => (search = view),
  });

  /** Counts the loads of the page's matches: only the latest one shows its answer. */
  let loads = 0;

  /** Asks for the matches of the tab's page. */
  function loadPage(id: number) {
    const load = ++loads;
    client.call("suggest", { tabId: id }).then(
      (result) => {
        if (load !== loads) return;
        page = result;
        pageError = null;
      },
      (failure: unknown) => {
        if (load === loads) pageError = errorText(callErrorCode(failure));
      },
    );
  }

  $effect(() => {
    if (tabId === undefined) return;
    if (tabId === null) {
      page = { kind: "unsupported" };
      return;
    }
    loadPage(tabId);
  });

  $effect(() => () => searcher.dispose());

  $effect(() => {
    cardView = emptySuggestions;
    fillError = null;
    cards = null;
    if (page?.kind !== "items" || typeof tabId !== "number") return;
    const checkout = new PopupCards(client, { tabId, origin: page.origin }, (view) => (cardView = view));
    cards = checkout;
    void checkout.load();
    return () => checkout.dispose();
  });

  $effect(() => {
    identityView = emptySuggestions;
    identities = null;
    if (!identitiesEnabled || page?.kind !== "items" || typeof tabId !== "number") return;
    const people = new PopupIdentities(client, { tabId, origin: page.origin }, (view) => (identityView = view));
    identities = people;
    void people.load();
    return () => people.dispose();
  });

  const result = $derived(search.kind === "results" ? search.result : page);
  const listOrigin = $derived(result?.kind === "items" ? result.origin : null);
  // Local matches can show during the first search, before logins arrive.
  // Never combine a checkout with results from another origin.
  const samePage = $derived(
    page?.kind === "items" &&
      !pageError &&
      (search.kind === "matches" || (search.error === null && (result === null || listOrigin === page.origin))),
  );
  const choices = $derived(samePage ? cardView.choices : null);
  const people = $derived(samePage ? identityView.choices : null);
  const suggestionError = $derived(cardView.error ?? identityView.error);

  const pageIcon = $derived(page?.kind === "items" ? page.icon : null);
  /** The origin of the page "New login" is for, if offered. */
  const createOrigin = $derived(page?.kind === "items" && page.create ? page.origin : null);
  const last = $derived(page?.kind === "items" ? page.last : null);
  $effect(() =>
    watchOptions(browser.storage.local as unknown as ObservableStorageArea, (options) => {
      showFavoritesRow = options.showFavoritesRow;
      identitiesEnabled = options.identities;
    }),
  );

  // Never request link data for a blocked page. Older apps answer null via
  // the background, leaving the existing popup and page search intact.
  $effect(() => {
    favorites = undefined;
    expanded = false;
    if (!page || page.kind === "blocked") return;
    // The grid on new tabs and pages without logins is independent of the optional row.
    if (page.kind === "items" && page.items.length > 0 && !showFavoritesRow) return;
    let current = true;
    client.call("list_links", {}).then(
      (value) => {
        if (current) favorites = value;
      },
      (failure: unknown) => {
        if (!current) return;
        favorites = null;
        snackbar?.show(errorText(callErrorCode(failure)));
      },
    );
    return () => {
      current = false;
    };
  });

  const searchDisabled = $derived((page?.kind === "unsupported" && !favorites) || page?.kind === "blocked");
  // On new tabs the field becomes available after the app answers.
  $effect(() => {
    if (!searchDisabled) field?.focus();
  });

  // A checkout can have cards without a matching login. Wait for its suggestions
  // before opening the favorites grid, and keep any retry action reachable.
  const checkoutVisible = $derived(
    cardView.loading ||
      !!cardView.choices?.items.length ||
      identityView.loading ||
      !!people?.items.length ||
      !!people?.focusRequired ||
      !!suggestionError ||
      !!fillError,
  );
  const automatic = $derived(
    page?.kind === "unsupported" ||
      (page?.kind === "items" && !page.items.length && !!favorites?.items.length && !checkoutVisible),
  );
  const linkSearch = $derived(!!favorites && (expanded || page?.kind === "unsupported"));
  const showLinks = $derived(!!favorites && !generatorOpen && (linkSearch || (!query && automatic)));
  // Keep the row mounted while typing so clearing the field can reverse the collapse.
  const hasFavoritesRow = $derived(
    showFavoritesRow &&
      !automatic &&
      !showLinks &&
      !generatorOpen &&
      !!favorites?.items.length &&
      !(narrow.current && detailOpen),
  );
  const linksQuery = $derived(showLinks ? query : null);
  // In the no-matches grid, a search still offers an explicit fill on this page.
  const openFirst = $derived(automatic && !!query);
  async function toggleFavorites() {
    expanded = !expanded;
    detailOpen = false;
    field?.focus();
    // Only animate an explicit switch, never the initial popup or incoming results.
    await tick();
    if (expanded) links?.revealGrid();
    else if (panes) returnToLogins(panes);
  }
  async function openLink(url: URL, background = false) {
    if (opening || busy !== null || creating) return;
    opening = true;
    try {
      await browser.tabs.create({ url: url.href, active: !background });
      if (!background) window.close();
    } catch {
      snackbar?.show(errorText("unknown"));
    } finally {
      opening = false;
    }
  }

  const list = $derived.by((): ListView => {
    const searching = search.kind === "results";
    if (search.kind === "results" && search.error !== null) return { kind: "error", text: errorText(search.error) };
    if (!searching && pageError !== null) return { kind: "error", text: pageError };
    if (result?.kind === "unsupported") {
      if (!searching && favorites === undefined) return { kind: "loading" };
      return { kind: "empty", icon: "block", text: t("browser_extension_page_unsupported_text") };
    }
    if (result?.kind === "blocked")
      return { kind: "empty", icon: "block", text: t("browser_extension_site_blocked_text") };
    const logins = result?.items ?? [];
    const rows = popupItems(
      logins,
      choices?.items ?? [],
      searchText,
      t("cipher_type_card"),
      searching,
      people,
      t("cipher_type_identity"),
    );
    if (!rows.items.length) {
      if (!result || cardView.loading || identityView.loading) return { kind: "loading" };
      if (people?.focusRequired && !searching)
        return { kind: "empty", icon: "person_outline", text: t("browser_extension_identity_focus") };
      const message =
        choices?.items.length || people?.items.length
          ? "browser_extension_vault_search_empty"
          : searching
            ? "browser_extension_search_empty"
            : "items_empty_label";
      return { kind: "empty", icon: "search_off", text: t(message) };
    }
    const note = result?.truncated
      ? tp(
          searching ? "browser_extension_search_truncated_plural" : "browser_extension_logins_truncated_plural",
          logins.length,
          logins.length,
        )
      : null;
    return { kind: "items", ...rows, note };
  });

  const items = $derived(list.kind === "items" ? list.items : []);
  const selectedIndex = $derived.by(() => {
    if (items.length === 0) return -1;
    if (picked === null || picked.page !== page || picked.query !== searchText) return 0;
    const { item } = picked;
    return Math.max(
      0,
      items.findIndex((it) => sameItem(it, item)),
    );
  });
  const selected = $derived(selectedIndex >= 0 ? items[selectedIndex]! : null);
  const actions = $derived(selected === null ? [] : itemActions(selected));
  const drilled = $derived(detailOpen || generatorOpen);
  // Keep the bottom surface in place while the row folds and the first search is pending.
  // No login is selected then, so the strip has no actionable buttons.
  const showActions = $derived(
    !showLinks && !generatorOpen && (actions.length > 0 || (hasFavoritesRow && list.kind === "loading")),
  );
  /** Narrow, the details are hidden until a row is opened: an action's error shows over the action strip. */
  const errorOverStrip = $derived(narrow.current && !drilled);
  // An action's error and progress show on its item only: typing may select another meanwhile.
  const selectedError = $derived(error !== null && selected && sameItem(error.item, selected) ? error.text : null);
  const selectedBusy = $derived(busy !== null && selected && sameItem(busy.item, selected) ? busy.action : null);

  const iconOf = (item: LoginItem) => itemIcon(item, pageIcon);

  function select(index: number) {
    const item = items[index];
    if (item === undefined || busy !== null) return;
    if (!selected || !sameItem(item, selected)) {
      error = null;
      fillError = null;
    }
    picked = { page, query: searchText, item };
    generator = null;
  }

  // A press on a row: the keys go on in the field, as in Quick search.
  function pick(item: Item) {
    select(items.indexOf(item));
    if (narrow.current && busy === null) detailOpen = true;
    field?.focus();
  }

  /** Scrolls the list to the row at [index]; the row takes no focus. */
  function reveal(index: number) {
    document.getElementById(optionId(LISTBOX_ID, index))?.scrollIntoView({ block: "nearest" });
  }

  function move(step: number) {
    const next = moveSelection(selectedIndex, items.length, step);
    if (next === null) return;
    select(next);
    reveal(next);
  }

  // Other items select their first row, which shows wherever the list was
  // scrolled: Enter fills the visible selection. After the rows render.
  $effect(() => {
    void items;
    untrack(() => reveal(selectedIndex));
  });

  function back() {
    detailOpen = false;
    generator = null;
    field?.focus();
  }

  function toggleGenerator(kind: "alias" | "password") {
    generator = generator === kind ? null : kind;
    if (!generatorOpen) detailOpen = false;
  }

  /** Whether text is selected where a key goes: Mod+C then copies it. */
  function hasTextSelection(target: EventTarget | null): boolean {
    if (target instanceof HTMLInputElement) return target.selectionStart !== target.selectionEnd;
    return (window.getSelection()?.toString() ?? "") !== "";
  }

  function onKeydown(event: KeyboardEvent) {
    if (start && document.querySelector("#phone-menu:popover-open")) return;
    // The field's Escape cleared it.
    if (event.defaultPrevented || event.isComposing) return;
    if (showLinks) {
      if (event.target instanceof Element && event.target.closest("dialog")) return;
      if (event.key === "Enter" && event.target === field && !query && field?.value.trim()) return;
      if (event.key === "Escape" && expanded && !query) {
        event.preventDefault();
        void toggleFavorites();
      } else links?.keydown(event, field);
      return;
    }
    const key = popupKey(event, { mac, inField: event.target === field, hasSelection: hasTextSelection(event.target) });
    if (key === null) return;
    if (key.kind === "move") {
      event.preventDefault();
      move(key.step);
      return;
    }
    const action = openFirst && key.action === "fill" ? "open" : key.action;
    if (generatorOpen || selected === null || !actions.includes(action)) return;
    if (selected.kind === "login" && searcher.pending && (action === "open" || action === "fill")) return;
    event.preventDefault();
    if (selected.kind !== "login" && (!event.isTrusted || event.repeat)) return;
    if (busy === null) void run(selected, action);
  }

  /** The text of a failed call, `null` for none. */
  function failureText(failure: unknown): string | null {
    const code = callErrorCode(failure);
    // The tab shows another page than the list's: the list follows it.
    if (code === "origin" && typeof tabId === "number") {
      loadPage(tabId);
      searcher.refresh();
    }
    // The tab closed or left the page while the app asked: no failure.
    return code === "cancelled" ? null : errorText(code);
  }

  /** The suggestions a card or identity row belongs to. */
  const checkoutOf = (item: Item) => (item.kind === "identity" ? identities : item.kind === "card" ? cards : null);
  const checkoutLoading = (item: Item | null) =>
    item?.kind === "identity" ? identityView.loading : item?.kind === "card" && cardView.loading;

  async function act(item: Item, action: PopupAction | UriCopy, body: () => Promise<void>) {
    const checkout = checkoutOf(item);
    fillError = null;
    busy = { item, action };
    error = null;
    createError = null;
    try {
      await body();
    } catch (failure) {
      if (item.kind !== "login") {
        // A declined fill may replace every handle. Keep its error on this checkout.
        if (checkout === checkoutOf(item)) fillError = failureText(failure);
      } else {
        const text = failureText(failure);
        if (text !== null) error = { item, text };
      }
    } finally {
      busy = null;
    }
  }

  const copied = () => snackbar?.show(t("copied_value"));

  async function copy(value: string) {
    await navigator.clipboard.writeText(value);
    copied();
  }

  function run(item: Item, action: PopupAction, event?: MouseEvent) {
    if (busy !== null || creating) return;
    if (item.kind !== "login") {
      const checkout = checkoutOf(item);
      if (action !== "fill" || (event && !event.isTrusted) || !checkout || !samePage || checkoutLoading(item)) return;
      return act(item, action, () => checkout.fill(item.handle));
    }
    if (typeof tabId !== "number" || listOrigin === null) return;
    const args = { tabId, handle: item.handle, origin: listOrigin };
    switch (action) {
      case "open": {
        const url = firstDestination(item);
        if (url) void openLink(url, event && backgroundClick(event));
        return;
      }
      case "fill":
        return act(item, action, async () => {
          await client.call("fill", args);
          window.close();
        });
      case "copy_username":
        return act(item, action, () => copy(item.username ?? ""));
      // The background copies values that need an approval: the app's prompt
      // takes focus and closes the popup, which would lose its own write.
      case "copy_password":
        return act(item, action, async () => {
          await client.call("copy_password", args);
          copied();
        });
      case "copy_totp":
        return act(item, action, async () => {
          await client.call("copy_totp", args);
          copied();
        });
    }
  }

  /** The app opens its Save login window with a new login for the page; the popup closes. */
  async function create() {
    // One action at a time, as for [run].
    if (busy !== null || creating || typeof tabId !== "number" || createOrigin === null) return;
    creating = true;
    error = null;
    createError = null;
    try {
      await client.call("create", { tabId, origin: createOrigin });
      window.close();
    } catch (failure) {
      createError = failureText(failure);
    } finally {
      creating = false;
    }
  }

  /** Copies linked URI [uri] of [item], as the username: no approval. */
  function copyUri(item: LoginItem, uri: UriCopy) {
    const value = itemDetailsOf(item).uris[uri.uri];
    if (busy !== null || creating || value === undefined) return;
    return act(item, uri, () => copy(value));
  }

  const onaction = (action: PopupAction | ItemCopy, event: MouseEvent) => {
    if (selected === null) return;
    if (typeof action === "string") void run(selected, action, event);
    else if (selected.kind === "login") void copyUri(selected, action);
  };
</script>

<svelte:window onkeydown={onKeydown} />

<div class={["vault", { raised: showActions }]}>
  <header class={["search-row", { joined: showLinks || hasFavoritesRow }]}>
    <Icon name="search" class="search-icon" />
    <!-- The primary action of the visible strip handles Enter. -->
    <input
      bind:this={field}
      class="search-field body-large"
      type="search"
      role={showLinks ? "searchbox" : "combobox"}
      aria-expanded={showLinks ? undefined : !(narrow.current && drilled)}
      aria-controls={showLinks ? undefined : LISTBOX_ID}
      aria-autocomplete="list"
      aria-activedescendant={!showLinks && selected !== null && !(narrow.current && drilled)
        ? optionId(LISTBOX_ID, selectedIndex)
        : undefined}
      placeholder={t("vault_main_search_placeholder")}
      aria-label={t("vault_main_search_placeholder")}
      maxlength={SEARCH_QUERY_MAX}
      autocomplete="off"
      spellcheck="false"
      disabled={searchDisabled}
      oninput={(event) => {
        // Narrow: the list shows again, for what is typed.
        detailOpen = false;
        fillError = null;
        searchText = event.currentTarget.value;
        if (!linkSearch) searcher.input(searchText);
      }}
      onkeydown={(event) => {
        searcher.keydown(event);
        // Escape cleared the field, as for oninput.
        if (event.defaultPrevented) {
          detailOpen = false;
          searchText = "";
          fillError = null;
        }
      }}
    />
    {#if createOrigin !== null}
      <button
        class="icon-btn"
        aria-label={t("browser_extension_new_login")}
        title={t("browser_extension_new_login")}
        disabled={busy !== null || creating}
        onclick={() => void create()}
      >
        <Icon name="add" />
      </button>
    {/if}
    {#if start}<PhoneLauncher {start} toolbar />{/if}
    {#if aliasOrigin !== null}
      <button
        class="icon-btn"
        aria-pressed={generator === "alias"}
        aria-label={t("browser_extension_alias_create")}
        title={t("browser_extension_alias_create")}
        onclick={() => toggleGenerator("alias")}
      >
        <Icon name="email" />
      </button>
    {/if}
    {#if PASSWORD_GENERATOR}
      <button
        class="icon-btn"
        aria-pressed={generator === "password"}
        aria-label={t("generator_header_password_title")}
        title={t("generator_header_password_title")}
        onclick={() => toggleGenerator("password")}
      >
        <Icon name="password" />
      </button>
    {/if}
    <button
      class="icon-btn"
      aria-label={t("settings_main_header_title")}
      title={t("settings_main_header_title")}
      onclick={() => void browser.runtime.openOptionsPage()}
    >
      <Icon name="settings" />
    </button>
  </header>

  {#if favorites && (showLinks || hasFavoritesRow)}
    {#key linksQuery}
      <Links
        bind:this={links}
        {client}
        {favorites}
        query={linksQuery}
        compact={hasFavoritesRow}
        collapsed={hasFavoritesRow && !!searchText.trim()}
        toggle={automatic ? null : toggleFavorites}
        onopen={openLink}
      />
    {/key}
  {/if}

  {#if !showLinks}
    <div class={["panes", { drilled }]} bind:this={panes}>
      <div class="list-pane">
        <ItemList
          view={list}
          listboxId={LISTBOX_ID}
          selected={selectedIndex}
          {last}
          {iconOf}
          onpick={pick}
          onopen={openLink}
        />
        {#if people?.focusRequired && list.kind === "items"}
          <p class="body-medium medium identity-focus">{t("browser_extension_identity_focus")}</p>
        {/if}
        {#if people?.truncated}
          <button
            class="btn btn-text btn-xs more-cards"
            disabled={identityView.loading || !!busy}
            onclick={() => void identities?.load(true)}
          >
            {t("browser_extension_more_identities")}
          </button>
        {/if}
        {#if choices?.truncated}
          <button
            class="btn btn-text btn-xs more-cards"
            disabled={cardView.loading || !!busy}
            onclick={() => void cards?.load(true)}
          >
            {t("browser_extension_more_cards")}
          </button>
        {/if}
      </div>

      <section
        class="detail-pane"
        {@attach narrow.current && drilled ? drillIn : undefined}
        aria-label={generator === "alias"
          ? t("browser_extension_alias_create")
          : generatorOpen
            ? t("generator_header_password_title")
            : selected?.name}
      >
        <div class="back-bar">
          <button
            class="icon-btn"
            aria-label={t("browser_extension_back")}
            title={t("browser_extension_back")}
            onclick={back}
          >
            <Icon name="arrow_back" />
          </button>
        </div>
        <!-- The flag first: while it's off, the build drops the generator's code (its styles stay, with the import). -->
        {#if generator === "alias" && aliasOrigin !== null && typeof tabId === "number"}
          <div {@attach detailEnter}>
            <Aliases {client} {tabId} origin={aliasOrigin} oncopied={copied} />
          </div>
        {:else if PASSWORD_GENERATOR && generator === "password"}
          <div {@attach detailEnter}>
            <Generator {client} {tabId} oncopied={copied} />
          </div>
        {:else if selected !== null}
          {#if selectedError && !errorOverStrip}
            <p class="banner" role="alert"><Icon name="error_outline" />{selectedError}</p>
          {/if}
          {#key `${selected.kind}:${selected.handle}`}
            <div {@attach detailEnter}>
              {#if selected.kind === "identity"}
                <IdentityDetail item={selected} />
              {:else if selected.kind === "card"}
                <CardDetail item={selected} />
              {:else}
                <ItemDetail
                  item={itemViewOf(selected, pageIcon, selected.handle === last)}
                  busy={selectedBusy}
                  {onaction}
                  shortcuts={{ mac }}
                  navigation={{ item: selected, onopen: openLink }}
                />
              {/if}
            </div>
          {/key}
        {:else}
          <!-- EmptyKeyguardBox of the app's two-pane layouts. -->
          <div class="watermark" aria-hidden="true">
            <Icon name="lock" size={48} />
            <Wordmark class="watermark-text" />
          </div>
        {/if}
      </section>
    </div>
  {/if}
  {#if samePage && !showLinks && !generatorOpen && (suggestionError || fillError)}
    <p class="banner strip-banner" role="alert">
      <Icon name="error_outline" />{suggestionError ? errorText(suggestionError) : fillError}
      {#if suggestionError}
        <button
          class="btn btn-text btn-xs"
          onclick={() => {
            fillError = null;
            if (cardView.error) void cards?.load();
            if (identityView.error) void identities?.load();
          }}>{t("retry")}</button
        >
      {/if}
    </p>
  {/if}
  {#if createError}
    <p class="banner strip-banner" role="alert"><Icon name="error_outline" />{createError}</p>
  {/if}
  {#if selectedError && errorOverStrip}
    <p class="banner strip-banner" role="alert"><Icon name="error_outline" />{selectedError}</p>
  {/if}
  {#if showActions}
    <ActionStrip {actions} {openFirst} {mac} busy={selectedBusy} disabled={checkoutLoading(selected)} {onaction} />
  {/if}

  <Snackbar bind:this={snackbar} />
</div>

<style>
  .vault {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-height: 0;
    /* The snackbar over the popup's footer, see App.svelte. */
    --snackbar-bottom: calc(16px + var(--popup-footer, 0px));
  }

  /* And over the action strip. */
  .raised {
    --snackbar-bottom: calc(60px + var(--popup-footer, 0px));
  }

  /* Quick search's field: no box; the icon turns primary while it has focus. */
  .search-row {
    display: flex;
    flex-shrink: 0;
    align-items: center;
    gap: 4px;
    height: 56px;
    padding: 0 8px 0 20px;
    border-bottom: 1px solid color-mix(in srgb, var(--outline) 22%, transparent);
  }
  .search-row.joined {
    border: none;
    height: 51px;
  }

  .search-row :global(.search-icon) {
    margin-inline-end: 20px;
    color: var(--on-surface);
    transition: color var(--duration-short) var(--ease-standard);
  }

  .search-row:has(.search-field:focus) :global(.search-icon) {
    color: var(--primary);
  }

  .search-row:has(.search-field:disabled) :global(.search-icon) {
    opacity: var(--disabled-content);
  }

  .search-field {
    flex: 1;
    min-width: 0;
    height: 100%;
    padding: 0;
    border: none;
    outline: none;
    background: transparent;
    color: inherit;
    appearance: none;
  }

  .search-field::placeholder {
    color: color-mix(in srgb, var(--on-surface) var(--text-medium-alpha), transparent);
  }

  .search-field:disabled::placeholder {
    color: color-mix(in srgb, var(--on-surface) var(--disabled-content), transparent);
  }

  /* Escape clears the field. */
  .search-field::-webkit-search-cancel-button {
    appearance: none;
  }

  .panes {
    display: flex;
    flex: 1;
    min-height: 0;
  }

  .identity-focus,
  .more-cards {
    margin: 0 8px 8px;
  }

  .list-pane {
    flex-shrink: 0;
    width: 42%;
    overflow-y: auto;

    background: var(--surface-container);
  }
  @media (prefers-color-scheme: light) {
    .list-pane :global(.group > .entry:not(:has([aria-selected="true"]))) {
      background: var(--surface);
    }
  }
  .detail-pane :global(.group > *) {
    background: var(--surface-container);
  }

  .detail-pane {
    position: relative;
    flex: 1;
    min-width: 0;
    overflow-y: auto;
    padding: 16px;
    background: var(--surface);
  }

  .back-bar {
    display: none;
  }

  /* Back points to the start of the line: right, in a right-to-left page. */
  :global([dir="rtl"]) .back-bar :global(.icon) {
    transform: scaleX(-1);
  }

  .detail-pane > .banner {
    margin-bottom: 16px;
  }

  .strip-banner {
    flex-shrink: 0;
    margin: 8px 16px;
  }

  .watermark {
    position: absolute;
    inset: 0;
  }

  .watermark :global(.watermark-text) {
    font: 400 45px/52px var(--font-sans);
    letter-spacing: 0;
  }

  /* One pane: the details cover the list. */
  @media (max-width: 559px) {
    .list-pane {
      width: 100%;
      border: none;
    }

    .drilled .list-pane,
    .panes:not(.drilled) .detail-pane {
      display: none;
    }

    .drilled .detail-pane {
      padding-top: 0;
    }

    .back-bar {
      position: sticky;
      top: 0;
      z-index: 1;
      display: flex;
      margin: 0 -16px 8px;
      padding: 4px 8px;
      background: var(--surface);
    }
  }
</style>
