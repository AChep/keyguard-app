<script lang="ts">
  import { t } from "../../i18n";
  import { transportOf, type ExtensionOptions, type OptionsStore } from "../../options/store";
  import Icon from "./Icon.svelte";

  let { store, options, flat = false }: { store: OptionsStore; options: ExtensionOptions; flat?: boolean } = $props();

  function change(select: HTMLSelectElement) {
    // A failed write leaves the options as they were, so Svelte wouldn't reset the select.
    store.setOptions({ webSocket: select.value === "websocket" }).catch(() => (select.value = transportOf(options)));
  }
</script>

<span class="choice" class:flat>
  <select
    aria-label={t("browser_extension_options_connection_title")}
    value={transportOf(options)}
    onchange={(event) => change(event.currentTarget)}
  >
    <option value="native">{t("browser_extension_options_connection_native")}</option>
    <option value="websocket">{t("browser_extension_options_connection_websocket")}</option>
  </select>
  <Icon name="expand_more" class="chevron" />
</span>

<style>
  /* Chromium 135+ supports a styled menu. Other browsers draw their own list. */

  .choice {
    --fill: var(--secondary-container);
    position: relative;
    display: inline-flex;
    max-width: 100%;
    color: var(--on-secondary-container);
  }

  .choice.flat {
    --fill: transparent;
    min-width: 0;
    margin-inline-start: auto;
    color: var(--primary);
  }

  .choice select {
    appearance: none;
    min-width: 0;
    min-height: 40px;
    margin: 0;
    padding-block: 0;
    padding-inline: 16px 44px;
    border: none;
    border-radius: var(--shape-full);
    background: var(--fill);
    color: inherit;
    font: var(--type-label-large);
    letter-spacing: var(--tracking-label-large);
    cursor: pointer;
    transition:
      background-color var(--duration-short) var(--ease-standard),
      border-radius var(--spring-fast-duration) var(--spring-fast);
  }

  .flat select {
    text-align: end;
  }

  .choice select:hover {
    background: color-mix(in srgb, currentColor var(--state-hover), var(--fill));
  }

  .choice select:active {
    background: color-mix(in srgb, currentColor var(--state-pressed), var(--fill));
  }

  .choice :global(.chevron) {
    position: absolute;
    top: 50%;
    inset-inline-end: 12px;
    width: 20px;
    height: 20px;
    translate: 0 -50%;
    pointer-events: none;
    transition: rotate var(--spring-fast-duration) var(--spring-fast);
  }

  @supports (appearance: base-select) {
    .choice select,
    .choice select::picker(select) {
      appearance: base-select;
    }

    .choice select {
      display: flex;
      align-items: center;
    }

    /* The chevron is drawn for every browser alike. */
    .choice select::picker-icon {
      display: none;
    }

    /* Open: the pill's corners tighten, as Expressive buttons do while pressed. */
    .choice select:open {
      border-radius: var(--shape-md);
    }

    .choice select:open + :global(.chevron) {
      rotate: 180deg;
    }

    /* Below the field, as a menu opens; above only when it doesn't fit there. */
    .choice select::picker(select) {
      position-area: block-end span-inline-end;
      position-try-order: normal;
      min-width: anchor-size(width);
      margin-block: 4px;
      padding: 4px;
      border: none;
      border-radius: var(--shape-lg);
      background: var(--surface-container);
      box-shadow: var(--elevation-3);
      color: var(--on-surface);
    }

    .choice option {
      display: flex;
      align-items: center;
      gap: 12px;
      min-height: 44px;
      padding: 0 16px 0 12px;
      border-radius: var(--shape-md);
      font: var(--type-label-large);
      letter-spacing: var(--tracking-label-large);
      cursor: pointer;
    }

    .choice option:hover {
      background: color-mix(in srgb, currentColor var(--state-hover), transparent);
    }

    /* The theme's focus outline, inside the picker's padding. */
    .choice option:focus-visible {
      outline-offset: -3px;
    }

    .choice option:checked {
      background: var(--secondary-container);
      color: var(--on-secondary-container);
    }

    .choice option::checkmark {
      order: -1;
    }

    .choice option:not(:checked)::checkmark {
      visibility: hidden;
    }
  }
</style>
