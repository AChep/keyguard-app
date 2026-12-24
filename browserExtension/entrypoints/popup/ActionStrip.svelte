<!--
  The actions of the selected item with their shortcuts, as the app's Quick
  search footer (QuickSearchActionStrip): SmartBadge chips in a bar that
  scrolls sideways.
-->
<script lang="ts">
  import { on } from "svelte/events";
  import { t, type I18nKey } from "../../src/lib/i18n";
  import LoadingIndicator from "../../src/lib/ui/components/LoadingIndicator.svelte";
  import type { UriCopy } from "../../src/lib/ui/itemDetails";
  import { ariaKeyShortcuts, SHORTCUTS, shortcutKeys, type PopupAction } from "../../src/lib/ui/popupKeys";

  const LABELS: Record<PopupAction, I18nKey> = {
    fill: "browser_extension_fill_button",
    open: "open_action",
    copy_username: "copy_username",
    copy_password: "copy_password",
    copy_totp: "copy_otp_code",
  };

  interface Props {
    actions: PopupAction[];
    mac: boolean;
    openFirst: boolean;
    /** The action in progress, or the detail pane's copy of a URI: the strip waits for either. */
    busy: PopupAction | UriCopy | null;
    disabled: boolean;
    onaction: (action: PopupAction, event: MouseEvent) => void;
  }

  let { actions, mac, busy, onaction, openFirst, disabled }: Props = $props();
  /** The default action: first, in the primary color, and on Enter. */
  const primary = $derived<PopupAction>(openFirst ? "open" : "fill");
  const ordered = $derived(actions.includes(primary) ? [primary, ...actions.filter((a) => a !== primary)] : actions);

  // A mouse wheel scrolls the strip sideways: it shows no scrollbar. Down
  // goes toward its end, which is to the left in a right-to-left page, where
  // `scrollLeft` counts down from 0.
  function scrollWithWheel(element: HTMLElement) {
    return on(
      element,
      "wheel",
      (event) => {
        if (Math.abs(event.deltaY) <= Math.abs(event.deltaX) || element.scrollWidth <= element.clientWidth) return;
        event.preventDefault();
        const rtl = getComputedStyle(element).direction === "rtl";
        element.scrollLeft += rtl ? -event.deltaY : event.deltaY;
      },
      { passive: false },
    );
  }
</script>

<div class="action-strip" {@attach scrollWithWheel}>
  {#each ordered as action (action)}
    {@const shortcut = action === primary ? SHORTCUTS.fill : action === "fill" ? null : SHORTCUTS[action]}
    <button
      class={["action-badge state-layer", { primary: action === primary, busy: busy === action }]}
      disabled={disabled || busy !== null}
      aria-keyshortcuts={shortcut ? ariaKeyShortcuts(shortcut, mac) : undefined}
      onclick={(event) => onaction(action, event)}
      onauxclick={(event) => {
        if (action === "open" && event.button === 1) onaction(action, event);
      }}
    >
      <span class="title">{t(LABELS[action])}</span>
      {#if busy === action}
        <LoadingIndicator label={t("loading")} size={16} contained={false} />
      {:else if shortcut}
        <!-- On one line: no spaces around the "+". -->
        <span class="shortcut body-small" aria-hidden="true"
          >{#each shortcutKeys(shortcut, mac) as key, index (index)}{#if index > 0}+{/if}<b>{key}</b>{/each}</span
        >
      {/if}
    </button>
  {/each}
</div>

<style>
  /* A 36px action and 8px padding on either side, even while waiting for a selection. */
  .action-strip {
    min-height: 52px;
  }

  /* The default action: theme.css's .action-badge in the primary color. */
  .action-badge.primary {
    background: var(--primary);
    color: var(--on-primary);
  }

  /* While another action runs; while the default action runs, its chip keeps its color for the indicator. */
  .action-badge.primary:disabled:not(.busy) {
    background: color-mix(in srgb, var(--on-surface) var(--disabled-container), transparent);
    color: color-mix(in srgb, var(--on-surface) var(--disabled-content), transparent);
  }

  .action-badge.primary :global(.indicator) {
    color: var(--on-primary);
  }

  .shortcut {
    color: color-mix(in srgb, currentColor var(--text-medium-alpha), transparent);
  }

  .shortcut b {
    font-weight: 700;
  }
</style>
