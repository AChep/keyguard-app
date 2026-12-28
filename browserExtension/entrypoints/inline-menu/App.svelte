<script lang="ts">
  import { tick } from "svelte";
  import PhonePanel from "../../src/lib/ui/components/PhonePanel.svelte";
  import { sectionLabel } from "../../src/lib/ui/identityLabels";
  import { t, tp } from "../../src/lib/i18n";
  import {
    itemIcon,
    type DetailsSide,
    type MenuEvent,
    type MenuItem,
    type MenuPhoneStatus,
    type MenuRequest,
    type MenuView,
  } from "../../src/lib/page/messages";
  import type { ClickGate } from "../../src/lib/ui/clickGate";
  import Avatar from "../../src/lib/ui/components/Avatar.svelte";
  import AliasProviderIcon from "../../src/lib/ui/components/AliasProviderIcon.svelte";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import LoadingIndicator from "../../src/lib/ui/components/LoadingIndicator.svelte";
  import Logo from "../../src/lib/ui/components/Logo.svelte";
  import { contentHeight, type EmbeddedPort } from "../../src/lib/ui/embedded";
  import { PASSWORD_GENERATOR } from "../../src/lib/ui/features";
  import { itemMarkers, joined, type ItemMarker } from "../../src/lib/ui/itemDetails";
  import { on } from "svelte/events";
  import {
    focusedButton,
    MenuFocus,
    onDetailsKeydown,
    onMenuKeydown,
    onMenuKeyup,
    revealUnpinned,
  } from "../../src/lib/ui/menuKeyboard";
  import { errorText, statusTitle } from "../../src/lib/ui/statusText";

  interface Props {
    port: EmbeddedPort<MenuRequest, MenuEvent>;
    gate: ClickGate;
  }

  let { port, gate }: Props = $props();

  let view = $state.raw<MenuView | { kind: "disconnected" }>({ kind: "loading" });
  let busy = $state(false);
  let disconnected = false;
  let openingPopup = false;
  let pickingAlias = $state(false);
  let error = $state<string | null>(null);
  let root = $state<HTMLElement | undefined>();
  const menuFocus = new MenuFocus();
  const rtl = document.documentElement.dir === "rtl";
  // Login handles are nonempty. The phone button participates in the same keyboard navigation.
  const phoneRow = "";
  let phone = $state<MenuPhoneStatus["stage"]>();
  const create = $derived(view.kind === "items" && view.create);
  let panel = $state.raw<Extract<MenuEvent, { kind: "phone" }> | null>(null);
  let savedScroll = 0;
  // The menu may still be as tall as the phone panel until the host resizes it.
  let clampedScroll: number | null = null;
  let selected = $state<string | null>(null);
  /** The side of the menu that the card beside it shows on, once the content script told. */
  let detailsSide: DetailsSide | null = null;

  $effect(() =>
    port.onEvent((event) => {
      switch (event.kind) {
        case "disconnected":
          // Normal dismissal also disconnects the port, sometimes before the frame disappears.
          disconnected = true;
          // A replacement status may still be waiting for the previous action's final busy event.
          if (view.kind === "status") busy = false;
          if (openingPopup) showToolbarInstructions();
          return;
        case "view":
          openingPopup = false;
          clampedScroll = null;
          if (panel && (event.refiltered || !event.phone)) clearPanel();
          if (event.refiltered) {
            selected = null;
            // The best matches are at the top.
            window.scrollTo(0, 0);
          }
          // Loading cards, keys or alias providers can move rows under the pointer.
          if (
            event.refiltered ||
            event.view.kind === "identities" ||
            event.view.kind === "cards" ||
            event.view.kind === "keys" ||
            (event.view.kind === "items" && event.view.aliases)
          )
            gate.restart();
          phone = event.phone;
          view = event.view;
          pickingAlias = false;
          error = null;
          return;
        case "phone":
          if (selected !== phoneRow) return;
          if (!panel) {
            clampedScroll = null;
            savedScroll = window.scrollY;
          }
          if (panel?.seq !== event.seq) {
            error = null;
            gate.restart();
          }
          panel = event;
          return;
        case "phone_unavailable":
          if (panel?.seq === event.seq) error = t("browser_extension_phone_fill_error");
          return;
        case "phone_stage":
          if (phone !== event.stage) gate.restart();
          phone = event.stage;
          return;
        case "busy":
          busy = event.busy;
          if (!busy) openingPopup = false;
          return;
        case "focus":
          if (root !== undefined) menuFocus.request(root);
          return;
        case "focus_row": {
          // Back from the card: the row of its login, or the first.
          if (root === undefined) return;
          const row = rowOf(root, event.handle ?? phoneRow);
          menuFocus.request(root, row instanceof HTMLButtonElement ? row : undefined);
          return;
        }
        case "shown":
          gate.shown();
          return;
        case "details_side":
          detailsSide = event.side;
          return;
        case "deselect":
          clearPanel();
          return;
        case "error":
          error = errorText(event.error);
          return;
      }
    }),
  );

  $effect(() => {
    const aliases = view.kind === "items" ? view.aliases : undefined;
    if (!aliases?.recent) return;
    const timer = setTimeout(
      () => {
        if (view.kind !== "items" || view.aliases !== aliases) return;
        gate.restart();
        pickingAlias = false;
        view = { ...view, aliases: aliases.providers.length ? { ...aliases, recent: null } : undefined };
      },
      Math.max(0, aliases.recent.expires - Date.now()),
    );
    return () => clearTimeout(timer);
  });

  /** The height last sent; 0 before the first. */
  let sentHeight = 0;
  /** Whether [sentHeight] is a [fixed] list's. */
  let sentFixed = false;

  /** The rows a [fixed] list shows: the half row tells that it scrolls. */
  const FIXED_ROWS = 2.5;
  /** A list of [MenuView] `fixedHeight`: its height doesn't tell which rows it has. */
  const fixed = $derived(!panel && view.kind === "items" && view.fixedHeight === true);
  /** A login row that is never seen, to measure a [fixed] list by. */
  let probe = $state<HTMLElement | null>(null);
  /** The panel at the frame's bottom: an error, the footer. */
  let bottom = $state<HTMLElement | null>(null);

  const px = (value: string) => Number.parseFloat(value) || 0;

  /**
   * The height of a [fixed] list, whatever its rows: [FIXED_ROWS] login rows
   * and the [bottom] panel, whose error no typing brings. `null` until the
   * probe row is laid out.
   */
  function fixedHeight(menu: HTMLElement): number | null {
    if (probe === null || probe.offsetHeight === 0) return null;
    const style = getComputedStyle(menu);
    const gap = px(style.rowGap);
    let height =
      px(style.paddingTop) + FIXED_ROWS * probe.offsetHeight + Math.floor(FIXED_ROWS) * gap + px(style.paddingBottom);
    if (bottom !== null) {
      // Its bottom margin takes the menu's padding: it sits edge to edge. Not
      // its top margin, which takes the room a short list leaves, and none of
      // a long one's.
      const box = getComputedStyle(bottom);
      height += gap + bottom.offsetHeight + px(box.marginBottom);
    }
    return Math.ceil(height);
  }

  /** The placeholder shows while the first matches load, unless that failed. */
  const placeholder = $derived(view.kind === "loading" && error === null);

  /**
   * The content script sizes the frame to the content, and shows the frame
   * at the first height it gets: not the first placeholder's, which the rows
   * would replace with a jump. A [fixed] list sends only its fixed height,
   * nothing until it can tell it, and keeps it through a placeholder: that
   * shows on a refresh only while the page has no logins at all, whatever
   * the filter.
   */
  function sendHeight() {
    if (root === undefined) return;
    const height = fixed ? fixedHeight(root) : contentHeight(root);
    if (height === null || (placeholder && (sentHeight === 0 || sentFixed))) return;
    sentFixed = fixed;
    if (height === sentHeight) return;
    sentHeight = height;
    port.send({ kind: "resize", height });
  }

  /** Each change of the menu's size: see [sendHeight]. */
  function watchSize(element: HTMLElement): () => void {
    const observer = new ResizeObserver(() => sendHeight());
    observer.observe(element);
    return () => observer.disconnect();
  }

  /**
   * The [bottom] panel stays at the frame's bottom over the rows that scroll,
   * `data-pinned`, unless it would take more than half the frame, where it
   * would hide the row that has focus. Rows that focus scrolls to stay clear
   * of it: the root's scroll padding is its height. Set on the element at
   * once, not through state, for focus to settle by it in the same update.
   *
   * The focused button stays in view as the panel or the frame changes, if
   * it showed: see [focusShown].
   */
  function reserveBottom() {
    const height =
      bottom === null ? 0 : bottom.offsetHeight + px(getComputedStyle(bottom).getPropertyValue("--bottom-gap"));
    const pinned = height > 0 && 2 * height <= window.innerHeight;
    bottom?.toggleAttribute("data-pinned", pinned);
    document.documentElement.style.scrollPaddingBottom = pinned ? `${height}px` : "";
    const active = root === undefined ? null : focusedButton(root);
    if (active !== null && focusShown) revealUnpinned(active);
    noteFocus();
  }

  /**
   * Whether the focused button showed, as of the last scroll, focus or
   * [reserveBottom]: then it stays in view as the frame or the panel changes.
   * Not a row the user scrolled away from, or behind the pinned panel.
   */
  let focusShown = false;

  /** Whether the focused button shows, in part, in the room the pinned [bottom] panel leaves, or in that panel. */
  function noteFocus() {
    const active = root === undefined ? null : focusedButton(root);
    if (active === null || active.closest("[data-pinned]") !== null) {
      focusShown = active !== null;
      return;
    }
    const room = window.innerHeight - px(document.documentElement.style.scrollPaddingBottom);
    const box = active.getBoundingClientRect();
    focusShown = box.bottom > 0 && box.top < room;
  }

  // At once for each view and error, before focus settles on a row below,
  // then for each change of the panel's size; the frame's, see
  // `svelte:window`.
  $effect(() => {
    void view;
    void error;
    reserveBottom();
  });
  $effect(() => {
    if (bottom === null) return;
    const observer = new ResizeObserver(() => reserveBottom());
    observer.observe(bottom);
    return () => observer.disconnect();
  });

  /** Whether the menu's page can scroll by [deltaY], a move up or down: not past its ends. */
  function pageScrolls(deltaY: number): boolean {
    const html = document.documentElement;
    const end = html.scrollHeight - html.clientHeight;
    return deltaY < 0 ? html.scrollTop > 0 : html.scrollTop < end - 1;
  }

  // A wheel, a touch drag or a middle click's autoscroll over the menu never
  // scrolls the page: whether it did would tell whether the list scrolls.
  // Only the list's own scroll goes through, up or down within its ends, and
  // zoom by a wheel with Ctrl alone. Browsers pass on the rest: what the list
  // can't take, a sideways move, a drag of more fingers, a wheel with Shift or
  // Alt (in Firefox, sideways or history), and autoscroll at the list's ends,
  // which can't be cancelled there, so it's off. Not `overscroll-behavior`:
  // Firefox ignores it on a frame's root, and WebKit then scrolls no frame by
  // the wheel; so a pen's drag, which sends no touch events, can still scroll
  // the page.
  $effect(() => {
    /** Cancels [event], a scroll by [deltaX] and [deltaY], unless the list takes it. */
    const contain = (event: Event, deltaX: number, deltaY: number) => {
      if (Math.abs(deltaX) >= Math.abs(deltaY) || !pageScrolls(deltaY)) event.preventDefault();
    };
    const wheel = (event: WheelEvent) => {
      const { ctrlKey, shiftKey, altKey, metaKey } = event;
      if (ctrlKey && !shiftKey && !altKey && !metaKey) return;
      if (ctrlKey || shiftKey || altKey || metaKey) event.preventDefault();
      else contain(event, event.deltaX, event.deltaY);
    };
    // The one finger's last point, for a drag.
    let last: { x: number; y: number } | null = null;
    const touch = (event: TouchEvent) => {
      const finger = event.touches.length === 1 ? event.touches[0] : undefined;
      last = finger === undefined ? null : { x: finger.clientX, y: finger.clientY };
    };
    const touchmove = (event: TouchEvent) => {
      const before = last;
      touch(event);
      if (!event.cancelable) return;
      if (before === null || last === null) event.preventDefault();
      else contain(event, before.x - last.x, before.y - last.y);
    };
    // Not passive, which Chrome makes a window's wheel and touch listeners.
    const off = [
      on(window, "wheel", wheel, { passive: false }),
      on(window, "touchmove", touchmove, { passive: false }),
      on(window, "touchstart", touch, { passive: true }),
      on(window, "touchend", touch, { passive: true }),
      on(window, "touchcancel", touch, { passive: true }),
    ];
    return () => off.forEach((stop) => stop());
  });

  // Each view and error at once: the hidden frame may get no ResizeObserver
  // callbacks until it shows. All that [fixedHeight] reads, which it may not
  // reach, and an error's text, which a short list's size may not show.
  $effect(() => {
    void view;
    void error;
    void probe;
    void bottom;
    sendHeight();
  });

  /** The login's row in the menu's page. */
  function rowOf(element: HTMLElement, handle: string): HTMLElement | null {
    return element.querySelector<HTMLElement>(`[data-handle="${CSS.escape(handle)}"]`);
  }

  /** The selected row's box sent last, or `null` for a `deselect`: the background gets each change once. */
  let sentSelection: { handle: string; top: number; height: number } | null = null;
  /** The frame request of [reportSelection], once one waits. */
  let selectionFrame = 0;

  /**
   * The card beside the menu shows the selected login's details, level with
   * its row: the background hears of the row's box, or of no selection. A
   * view without the row drops the selection. Once a frame, however often the
   * selection, the view or the frame's scroll and size change; the background
   * hides the card while an action runs.
   */
  function reportSelection() {
    if (selectionFrame !== 0) return;
    selectionFrame = requestAnimationFrame(() => {
      selectionFrame = 0;
      // The compact view temporarily replaces the row that owns the selection.
      if (panel) return;
      const handle = view.kind === "items" || phone ? selected : null;
      const box = handle === null || root === undefined ? undefined : rowOf(root, handle)?.getBoundingClientRect();
      if (box === undefined) selected = null;
      const next =
        handle === null || box === undefined
          ? null
          : { handle, top: Math.round(box.top), height: Math.round(box.height) };
      const sent = sentSelection;
      const same =
        next === null || sent === null
          ? next === sent
          : next.handle === sent.handle && next.top === sent.top && next.height === sent.height;
      if (same) return;
      sentSelection = next;
      port.send(next === null ? { kind: "deselect" } : { kind: "select", ...next, handle: next.handle || null });
    });
  }

  $effect(() => {
    void view;
    void selected;
    reportSelection();
  });

  $effect(() => () => cancelAnimationFrame(selectionFrame));

  // A requested focus goes to the first row once there is one; and a row keeps
  // it after an action, which disables the rows. See MenuFocus.
  $effect(() => {
    if (root !== undefined && view.kind !== "loading" && !busy) menuFocus.settle(root);
  });

  /** The frame outlived the background. Replace actions that no longer work. */
  function showToolbarInstructions() {
    clearPanel();
    phone = undefined;
    view = { kind: "disconnected" };
    error = errorText("popup_unavailable");
  }

  /** Acts on trusted clicks only, once the menu was visible for a while. Enter clicks too, and Space but on a login's row. */
  function act(event: MouseEvent, request: MenuRequest) {
    if (busy || !gate.allows(event)) return;
    if (disconnected && view.kind === "status") return showToolbarInstructions();
    openingPopup = request.kind === "open_popup";
    error = null;
    port.send(request);
  }

  function pick(event: MouseEvent, item: MenuItem) {
    if (view.kind !== "items") return;
    act(event, view.role === "otp" ? { kind: "totp", handle: item.handle } : { kind: "fill", handle: item.handle });
  }

  function clearPanel() {
    selected = null;
    if (!panel) return;
    panel = null;
    error = null;
    gate.restart();
  }

  function back() {
    clearPanel();
    sentSelection = null;
    port.send({ kind: "deselect" });
    void tick().then(() => {
      if (!root || panel) return;
      window.scrollTo(0, savedScroll);
      if (window.scrollY < savedScroll) clampedScroll = window.scrollY;
      const row = rowOf(root, phoneRow);
      menuFocus.request(root, row instanceof HTMLButtonElement ? row : undefined);
    });
  }

  // Space and a click on the phone row share the same selection. Hiding a card always works.
  function select(handle: string | null) {
    if (handle !== null) {
      if (busy) return;
      if (disconnected && view.kind === "status") return showToolbarInstructions();
    }
    selected = handle;
  }

  function onKeydown(event: KeyboardEvent) {
    if (root === undefined) return;
    const close = () => {
      openingPopup = false;
      port.send({ kind: "close" });
    };
    if (panel) return onDetailsKeydown(event, root, { back, close, rtl });
    onMenuKeydown(event, root, {
      close,
      details: selected,
      select,
      focusDetails: (handle) => port.send({ kind: "details_focus", handle: handle || null }),
      rtl,
      side: detailsSide,
    });
  }

  function onKeyup(event: KeyboardEvent) {
    if (!panel && root !== undefined) onMenuKeyup(event, root);
  }

  // The frame got focus: only a request that came before it moves focus to a row.
  function onFocus() {
    if (root !== undefined) menuFocus.settle(root);
  }

  // The card stays while focus went into it: the background tells once it left both, for the page or the window.
  function onBlur(event: FocusEvent) {
    if (event.target !== window) return;
    menuFocus.blur();
    port.send({ kind: "blurred" });
  }
</script>

{#snippet markerIcons(markers: ItemMarker[])}
  {#each markers as marker (marker.icon)}
    <span class="marker" title={marker.label}
      ><Icon name={marker.icon} size={16} /><span class="sr-only">{marker.label}</span></span
    >
  {/each}
{/snippet}

{#snippet login(item: MenuItem, lastHandle: string | null, icon: string | null)}
  {@const markers = itemMarkers(item)}
  {@const last = item.handle === lastHandle}
  <button class="row" role="menuitem" data-handle={item.handle} disabled={busy} onclick={(event) => pick(event, item)}>
    <!-- A suggested login may be for another site: not the page's icon. -->
    <Avatar name={item.name} icon={itemIcon(item, icon)} artwork={item.icon} size={32} />
    <span class="row-content">
      <span class="row-title">{item.name}</span>
      <span class="row-text">{joined(item.username, item.account)}</span>
    </span>
    {#if markers.length > 0 || last}
      <span class="trailing">
        {@render markerIcons(markers)}
        {#if last}
          <span class="chip">{t("browser_extension_last_used")}</span>
        {/if}
      </span>
    {/if}
  </button>
{/snippet}

<svelte:window
  onkeydown={onKeydown}
  onkeyup={onKeyup}
  onfocus={onFocus}
  onblur={onBlur}
  onscroll={() => {
    reportSelection();
    noteFocus();
  }}
  onresize={() => {
    // Retry once only if the user has not scrolled since pressing Back.
    if (clampedScroll === window.scrollY) window.scrollTo(0, savedScroll);
    clampedScroll = null;
    reportSelection();
    reserveBottom();
  }}
  onmousedown={(event) => {
    // No autoscroll, see `contain`.
    if (event.button === 1) event.preventDefault();
  }}
/>

<div
  class={["menu", { fixed }]}
  bind:this={root}
  {@attach watchSize}
  role={panel ? "group" : "menu"}
  aria-label={t("browser_extension_name")}
  aria-busy={busy}
  onfocusin={(event) => {
    menuFocus.focusIn(event.target);
    // Once a key's focus scrolled the row in, see focusButton.
    queueMicrotask(noteFocus);
  }}
>
  {#if busy}
    <!-- Over the frame's top edge: the rows don't move. -->
    <div class="linear-progress busy" role="progressbar" aria-label={t("loading")}></div>
  {/if}
  {#if panel}
    <div
      class="compact"
      {@attach () => {
        window.scrollTo(0, 0);
        if (root) menuFocus.request(root);
      }}
    >
      <button
        class="btn btn-text btn-xs"
        onclick={(event) => {
          if (gate.allows(event)) back();
        }}
      >
        <Icon name="arrow_back" size={16} />{t("browser_extension_phone_back_to_logins_button")}
      </button>
      {#if error}
        <p class="banner" role="alert"><Icon name="error_outline" />{error}</p>
      {/if}
      <PhonePanel
        status={panel.status}
        origin={panel.origin}
        {busy}
        onaction={(event, action) => {
          if (panel) act(event, { kind: "phone", seq: panel.seq, action });
        }}
      />
    </div>
  {:else if view.kind === "loading" || view.kind === "disconnected"}
    {#if placeholder}
      <div class="skeleton placeholder" role="progressbar" aria-label={t("loading")}></div>
    {/if}
  {:else if view.kind === "status"}
    <div class="state">
      <Logo size={32} />
      <p class="state-text title-small">{statusTitle(view.status)}</p>
    </div>
    <div class="actions">
      <button class="btn btn-text btn-xs" disabled={busy} onclick={(event) => act(event, { kind: "open_popup" })}>
        {t("autofill_open_keyguard")}
      </button>
    </div>
  {:else if view.kind === "locked"}
    <div class="state">
      <span class="tile secondary"><Icon name="lock" size={20} /></span>
      <p class="state-text body-medium">
        {t(view.unlocking ? "browser_extension_unlock_pending_text" : "browser_extension_locked_text")}
      </p>
    </div>
    <div class="actions">
      <button
        class="btn btn-filled btn-xs"
        disabled={busy || view.unlocking}
        onclick={(event) => act(event, { kind: "unlock" })}
      >
        <Icon name="lock_open" />
        {t("autofill_unlock_keyguard")}
      </button>
    </div>
  {:else if view.kind === "blocked"}
    <div class="state">
      <span class="tile neutral"><Icon name="block" size={20} /></span>
      <div class="state-text">
        <p class="host title-small">{view.host}</p>
        <p class="body-small medium">{t("browser_extension_site_blocked_text")}</p>
      </div>
    </div>
  {:else if view.kind === "identities"}
    {#each view.items as item (item.handle)}
      <button
        class="row"
        role="menuitem"
        disabled={busy}
        onclick={(event) => act(event, { kind: "fill_identity", handle: item.handle })}
      >
        <span class="tile primary"><Icon name="person_outline" size={20} /></span>
        <span class="row-content">
          <bdi class="row-title">{item.title.trim() || t("cipher_type_identity")}</bdi>
          <span class="row-text">{sectionLabel(view.mode)}</span>
        </span>
      </button>
    {:else}
      <p class="empty body-medium">{t("browser_extension_identities_empty")}</p>
    {/each}
    {#if view.truncated}
      <button
        class="row text"
        role="menuitem"
        disabled={busy}
        onclick={(event) => act(event, { kind: "more_identities" })}
      >
        {t("browser_extension_more_identities")}
      </button>
    {/if}
  {:else if view.kind === "cards"}
    {#each view.items as item (item.handle)}
      <button
        class="row"
        role="menuitem"
        disabled={busy}
        onclick={(event) => act(event, { kind: "fill_card", handle: item.handle })}
      >
        <Avatar name={item.brand ?? t("cipher_type_card")} artwork={item.icon} size={32}
          ><span class="tile primary"><Icon name="credit_card" size={20} /></span></Avatar
        >
        <span class="row-content">
          <bdi class="row-title">{item.brand || t("cipher_type_card")}</bdi>
          <bdi class="row-text" dir="ltr">•••• {item.last4}</bdi>
        </span>
      </button>
    {:else}
      <p class="empty body-medium">{t("browser_extension_cards_empty")}</p>
    {/each}
    {#if view.truncated}
      <button class="row text" role="menuitem" disabled={busy} onclick={(event) => act(event, { kind: "more_cards" })}>
        {t("browser_extension_more_cards")}
      </button>
    {/if}
  {:else if view.kind === "keys"}
    {#each view.items as item (item.handle)}
      {@const markers = itemMarkers(item)}
      <button
        class="row"
        role="menuitem"
        disabled={busy}
        onclick={(event) => act(event, { kind: "fill_key", handle: item.handle })}
      >
        <Avatar name={item.name} artwork={item.icon} size={32}
          ><span class="tile primary"><Icon name="key" size={20} /></span></Avatar
        >
        <span class="row-content">
          <bdi class="row-title">{item.name}</bdi>
          <bdi class="row-text">{joined(item.account, item.fingerprint)}</bdi>
        </span>
        {#if markers.length > 0}
          <span class="trailing">{@render markerIcons(markers)}</span>
        {/if}
      </button>
    {:else}
      <p class="empty body-medium">
        {t(view.role === "gpg-key" ? "browser_extension_gpg_keys_empty" : "browser_extension_ssh_keys_empty")}
      </p>
    {/each}
  {:else if view.kind === "items"}
    {@const generate = PASSWORD_GENERATOR && view.role === "new-password"}
    {@const aliases = view.aliases}
    {@const actions = view.passkeys.length > 0 || view.totp !== null || generate || !!aliases}
    {@const split = view.items.findIndex((item) => !item.matched)}
    {@const matched = split < 0 ? view.items : view.items.slice(0, split)}
    {@const suggested = split < 0 ? [] : view.items.slice(split)}
    {#if fixed}
      <div class="row probe" aria-hidden="true" bind:this={probe}>
        <span class="tile"></span>
        <span class="row-content"><span class="row-title">&nbsp;</span><span class="row-text">&nbsp;</span></span>
      </div>
    {/if}
    {#each view.passkeys as passkey (passkey.handle)}
      <button
        class="row"
        role="menuitem"
        disabled={busy}
        onclick={(event) => act(event, { kind: "passkey", handle: passkey.handle })}
      >
        <span class="tile tertiary"><Icon name="key" size={20} /></span>
        <span class="row-content">
          <span class="row-title"
            >{passkey.user_display_name || passkey.user_name || t("passkey_unknown_username")}</span
          >
          <span class="row-text">{joined(passkey.item, passkey.account)}</span>
        </span>
      </button>
    {/each}
    {#if view.totp}
      {@const remembered = view.totp}
      <button
        class="row"
        role="menuitem"
        disabled={busy}
        onclick={(event) => act(event, { kind: "totp", handle: remembered.handle })}
      >
        <Avatar name={remembered.name} artwork={remembered.icon} size={32}
          ><span class="tile primary"><Icon name="two_fa" size={20} /></span></Avatar
        >
        <span class="row-content">
          <span class="row-title">{t("browser_extension_menu_fill_totp")}</span>
          <span class="row-text">{joined(remembered.name, remembered.username)}</span>
        </span>
      </button>
    {/if}
    <!-- The flag itself, not the derived `generate`: the build drops the row's code while it's off. -->
    {#if PASSWORD_GENERATOR && generate}
      <button class="row" role="menuitem" disabled={busy} onclick={(event) => act(event, { kind: "generate" })}>
        <span class="tile primary"><Icon name="password" size={20} /></span>
        <span class="row-content">
          <span class="row-title">{t("browser_extension_menu_generate_password")}</span>
        </span>
      </button>
    {/if}
    {#if aliases}
      {@const direct = aliases.providers.length === 1 && !aliases.recent}
      {#if aliases.recent}
        <button class="row" role="menuitem" disabled={busy} onclick={(event) => act(event, { kind: "reuse_alias" })}>
          <span class="tile primary"><Icon name="history" size={20} /></span>
          <span class="row-content"
            ><span class="row-title">{t("browser_extension_alias_reuse")}</span>
            <span class="row-text" dir="ltr">{aliases.recent.alias}</span></span
          >
        </button>
      {/if}
      {#if aliases.providers.length > 0 && !direct}
        <button
          class="row"
          role="menuitem"
          disabled={busy}
          aria-expanded={pickingAlias}
          onclick={(event) => {
            if (gate.allows(event)) {
              pickingAlias = !pickingAlias;
              gate.restart();
            }
          }}
        >
          <span class="tile primary"><Icon name={aliases.recent ? "add_circle_outline" : "email"} size={20} /></span>
          <span class="row-content"
            ><span class="row-title"
              >{t(aliases.recent ? "browser_extension_alias_another" : "browser_extension_alias_create")}</span
            ></span
          >
          <Icon name="expand_more" size={18} />
        </button>
      {/if}
      {#if direct || pickingAlias}
        {#each aliases.providers as provider (provider.handle)}
          <button
            class="row"
            role="menuitem"
            disabled={busy}
            onclick={(event) => act(event, { kind: "create_alias", handle: provider.handle })}
          >
            <AliasProviderIcon provider={provider.service} />
            <span class="row-content"
              ><span class="row-title">{t("browser_extension_alias_with_provider", provider.name)}</span>
              {#if provider.name !== provider.service}<span class="row-text">{provider.service}</span>{/if}</span
            >
          </button>
        {/each}
        {#if aliases.privateWindow}<p class="note body-small">{t("browser_extension_alias_private")}</p>{/if}
      {/if}
    {/if}
    {#if actions && matched.length > 0}
      <div class="divider" role="separator"></div>
    {/if}
    {#each matched as item (item.handle)}
      {@render login(item, view.last, view.icon)}
    {/each}
    {#if suggested.length > 0}
      {#if actions || matched.length > 0}
        <div class="divider" role="separator"></div>
      {/if}
      <!-- The label isn't a button: the arrow keys skip it. -->
      <div class="section" role="group" aria-labelledby="suggested">
        <p class="section-header in-list" id="suggested" aria-hidden="true">{t("autofill_suggested")}</p>
        {#each suggested as item (item.handle)}
          {@render login(item, view.last, view.icon)}
        {/each}
      </div>
    {/if}
    {#if view.items.length === 0 && !actions && !(view.filtered && view.truncated)}
      <p class="empty body-medium">
        {view.role === "otp" ? t("browser_extension_menu_no_totp") : t("autofill_no_matching_logins")}
      </p>
    {/if}
    {#if view.filtered}
      <button class="row text" role="menuitem" disabled={busy} onclick={(event) => act(event, { kind: "show_all" })}>
        {t("browser_extension_show_all_items")}
      </button>
    {/if}
    {#if view.truncated}
      <p class="note body-small">
        {#if view.filtered}
          {t("browser_extension_filtered_logins_truncated")}
        {:else}
          {tp("browser_extension_logins_truncated_plural", view.items.length, view.items.length)}
        {/if}
      </p>
    {/if}
  {/if}
  {#if !panel && (error || create || phone)}
    <!-- The error and the footer, at the frame's bottom: see reserveBottom. -->
    <div class="bottom" bind:this={bottom}>
      {#if error}
        <p class="banner" role="alert"><Icon name="error_outline" />{error}</p>
      {/if}
      {#if create || phone}
        <div class="footer">
          {#if create}
            <button
              class="action-badge state-layer"
              role="menuitem"
              disabled={busy}
              onclick={(event) => act(event, { kind: "create" })}
            >
              <Icon name="add" size={16} />
              {t("browser_extension_new_login")}
            </button>
          {/if}
          {#if phone}
            <button
              class="action-badge state-layer phone"
              role="menuitem"
              data-handle={phoneRow}
              aria-expanded={selected === phoneRow}
              disabled={busy}
              onclick={(event) => {
                if (gate.allows(event)) select(selected === phoneRow ? null : phoneRow);
              }}
            >
              {#if phone === "pending"}
                <LoadingIndicator label={t("browser_extension_phone_pending_text")} size={16} contained={false} />
              {:else}
                <Icon name="smartphone" size={16} />
              {/if}
              {t(
                phone === "setup"
                  ? "browser_extension_phone_use_button"
                  : phone === "pending"
                    ? "browser_extension_phone_waiting_label"
                    : "phone_share_fill",
              )}
            </button>
          {/if}
        </div>
      {/if}
    </div>
  {/if}
</div>

<style>
  .menu {
    display: flex;
    flex-direction: column;
    gap: 2px;
    padding: 4px;
  }

  /* At a fixed height, a short list leaves room: the bottom panel stays at the frame's bottom. */
  .menu.fixed {
    min-height: 100vh;
  }

  /* A scrollbar that takes room, as on Windows, would narrow a list that scrolls: an error might wrap otherwise. */
  :global(html:has(.menu.fixed)) {
    scrollbar-gutter: stable;
  }

  /* Nor sideways, whatever rows a narrow frame shows: arrow keys would scroll it, or the page past it. */
  :global(html) {
    overflow-x: hidden;
  }

  .menu.fixed .bottom {
    margin-top: auto;
  }

  /* Indeterminate, over the frame's top edge, which rounds its ends. */
  .busy {
    position: fixed;
    top: 0;
    right: 0;
    left: 0;
    z-index: 2;
    height: 3px;
    border-radius: 0;
  }

  /* Out of the flow and never seen: it only has a login row's height. */
  .probe {
    position: absolute;
    top: 0;
    left: 0;
    visibility: hidden;
    pointer-events: none;
  }

  .placeholder {
    height: 52px;
    border-radius: var(--shape-md);
  }

  /*
   * Rows: 12px corners, the app's 8 by 12 padding. A row focused by the
   * keyboard takes the secondary container and an inset ring: an outer one
   * would be cut by the frame.
   */
  .row {
    padding: 8px 12px;
    border-radius: var(--shape-md);
  }

  .row:focus-visible {
    outline: 2px solid var(--secondary);
    outline-offset: -2px;
    background: var(--secondary-container);
    color: var(--on-secondary-container);
  }

  /* Rows are disabled only while an action runs: the progress bar tells it, the rows stay as they are. */
  .row:disabled > :global(*) {
    opacity: 1;
  }

  .row-title {
    font: var(--type-title-small);
    letter-spacing: var(--tracking-title-small);
  }

  .row-text {
    font: var(--type-body-small);
    letter-spacing: var(--tracking-body-small);
  }

  /* An action's or a passkey's icon, in a tile of an avatar's size and shape. */
  .secondary {
    background: var(--secondary-container);
    color: var(--on-secondary-container);
  }

  .tertiary {
    background: var(--tertiary-container);
    color: var(--on-tertiary-container);
  }

  .neutral {
    background: var(--surface-container-highest);
    color: var(--on-surface-variant);
  }

  .trailing {
    display: flex;
    min-width: 0;
    align-items: center;
    gap: 6px;
  }

  /* In a narrow frame the chip gives way, cut short: the menu doesn't scroll sideways. */
  .trailing .chip {
    display: block;
    flex-shrink: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .marker {
    display: flex;
    color: color-mix(in srgb, currentColor var(--text-medium-alpha), transparent);
  }

  /* Not the segmented .group of theme.css: its rows sit on the menu's surface. */
  .section {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .divider {
    flex-shrink: 0;
    height: 1px;
    margin: 4px 12px;
    background: var(--outline-variant);
  }

  /* Locked, blocked and other states: a tile and text, actions below at the end. */
  .state {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 12px 4px;
  }

  .state-text {
    flex: 1;
    min-width: 0;
    margin: 0;
    overflow-wrap: anywhere;
  }

  .state-text p {
    margin: 0;
  }

  .host {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .medium {
    color: color-mix(in srgb, var(--on-surface) var(--text-medium-alpha), transparent);
  }

  .actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 8px;
    padding: 4px 8px 8px;
  }

  .empty,
  .note {
    margin: 0;
    color: color-mix(in srgb, var(--on-surface) var(--text-medium-alpha), transparent);
  }

  .empty {
    padding: 14px 12px;
  }

  /* Text in a narrow frame wraps, long words too: the menu doesn't scroll sideways. */
  .empty,
  .note,
  .text,
  .banner {
    overflow-wrap: anywhere;
  }

  .note {
    padding: 4px 12px 8px;
  }

  .banner {
    margin: 8px 8px 0;
  }

  .banner:last-child {
    margin-bottom: 8px;
  }

  /* Edge to edge at the frame's bottom, past the menu's padding. The rows show blurred through it as they scroll. */
  .bottom {
    --bottom-gap: 2px;
    margin: var(--bottom-gap) -4px -4px;
    /*
     * 60% of a color 3% toward the text: over the menu's own background it
     * comes out as the surface-container-high it was, in light and dark.
     */
    background: color-mix(
      in srgb,
      color-mix(in srgb, var(--surface-container-high), var(--on-surface) 3%) 60%,
      transparent
    );
    backdrop-filter: blur(10px);
  }

  .bottom:global([data-pinned]) {
    position: sticky;
    bottom: 0;
    z-index: 1;
  }

  /* An error alone, as when the first matches fail to load: edge to edge at the top too. */
  .bottom:first-child {
    margin-top: -4px;
  }

  .footer {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 8px;
  }

  .compact {
    padding: 4px 8px 8px;
  }
  .compact > .btn {
    margin-bottom: 10px;
    white-space: normal;
  }
  .compact:dir(rtl) > .btn :global(svg) {
    transform: scaleX(-1);
  }

  .footer .phone {
    margin-inline-start: auto;
  }

  .footer .phone[aria-expanded="true"] {
    background: var(--primary-container);
    color: var(--on-primary-container);
  }

  /* Each action wraps in a narrow frame, long words too: the menu doesn't scroll sideways. */
  .footer .action-badge {
    flex-shrink: 1;
    min-width: 0;
    white-space: normal;
    overflow-wrap: anywhere;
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
