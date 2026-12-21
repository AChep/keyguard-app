<script lang="ts">
  import { t } from "../../src/lib/i18n";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import PhonePanel from "../../src/lib/ui/components/PhonePanel.svelte";

  let { start, toolbar = false }: { start: () => void; toolbar?: boolean } = $props();
  let menu: HTMLDivElement;
  let trigger: HTMLButtonElement;
  let labelWidth = $state(0);
  const compact = $derived(toolbar && labelWidth > 110);

  function close() {
    menu.hidePopover();
    trigger.focus();
  }
</script>

<button
  bind:this={trigger}
  class={compact ? "icon-btn" : toolbar ? "btn btn-text btn-xs" : "btn btn-tonal"}
  popovertarget="phone-menu"
  title={t("browser_extension_phone_use_button")}
  aria-label={t("browser_extension_phone_use_button")}
>
  <Icon name="smartphone" />
  <span class:compact><span bind:offsetWidth={labelWidth}>{t("browser_extension_phone_use_button")}</span></span>
</button>
<div
  bind:this={menu}
  id="phone-menu"
  popover="auto"
  class:toolbar
  ontoggle={(event) => {
    if (event.newState === "open") menu.querySelector<HTMLButtonElement>(".btn-filled")?.focus();
  }}
>
  <PhonePanel
    status={{ stage: "setup", seconds: 0 }}
    onclose={close}
    onaction={() => {
      close();
      start();
    }}
  />
</div>

<style>
  /* Measure the label even in icon mode, without widening the search row. */
  button span span {
    display: inline-block;
  }
  .compact {
    position: absolute;
    width: 0;
    height: 0;
    overflow: clip;
    white-space: nowrap;
  }
  .btn-tonal {
    max-width: 100%;
    height: auto;
    min-height: var(--btn-height);
    white-space: normal;
    overflow-wrap: anywhere;
  }
  #phone-menu {
    position: fixed;
    width: min(320px, calc(100vw - 24px));
    max-height: calc(100vh - 24px);
    padding: 16px;
    border: 0;
    border-radius: var(--shape-lg);
    background: var(--surface-container);
    color: var(--on-surface);
    box-shadow: var(--elevation-3);
  }
  #phone-menu.toolbar {
    inset: 56px auto auto;
    inset-inline-end: 12px;
    margin: 0;
    max-height: calc(100vh - 68px);
  }
</style>
