<script lang="ts">
  import { t } from "../../src/lib/i18n";
  import Icon from "../../src/lib/ui/components/Icon.svelte";

  let { report, open = $bindable(false) }: { report: string; open: boolean } = $props();
  let result = $state<"copied" | "failed" | null>(null);

  const copied = $derived(result === "copied");

  async function copy() {
    try {
      await navigator.clipboard.writeText(report);
      result = "copied";
    } catch {
      result = "failed";
    }
  }
</script>

<details bind:open>
  <summary class="label-large">{t("browser_extension_error_details")}</summary>
  <div class="report" dir="ltr">
    <pre>{report}</pre>
    <button
      class="icon-btn"
      aria-label={t("browser_extension_copy_details")}
      title={t(copied ? "browser_extension_details_copied" : "browser_extension_copy_details")}
      onclick={copy}
    >
      <Icon name={copied ? "check" : "content_copy"} />
    </button>
    <span class="sr-only" role="status">{copied ? t("browser_extension_details_copied") : ""}</span>
    {#if result === "failed"}
      <p class="body-small" dir="auto" role="alert">{t("browser_extension_details_copy_failed")}</p>
    {/if}
  </div>
</details>

<style>
  details {
    width: 100%;
    margin-top: 8px;
  }
  summary {
    width: fit-content;
    margin-inline: auto;
    padding: 6px 8px;
    color: var(--primary);
    cursor: pointer;
  }
  .report {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: start;
    border-radius: var(--shape-md);
    background: var(--surface-container);
    padding: 4px;
    color: var(--on-surface-variant);
  }
  pre {
    margin: 8px;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    text-align: start;
    font: 12px/18px monospace;
    user-select: text;
  }
  .icon-btn {
    color: var(--primary);
  }
  .icon-btn :global(.icon) {
    width: 20px;
    height: 20px;
  }
  .sr-only {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }
  p {
    grid-column: 1 / -1;
    margin: 4px 8px 8px;
    color: var(--error);
  }
</style>
