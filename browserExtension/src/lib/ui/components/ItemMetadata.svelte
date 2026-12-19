<script lang="ts">
  import { t } from "../../i18n";
  import type { DetailLines } from "../itemDetails";
  import Icon from "./Icon.svelte";

  let { lines }: { lines: Pick<DetailLines, "folder" | "modified"> } = $props();
</script>

{#if lines.folder !== null}
  <h3 class="section-header">{t("folder")}</h3>
  <div class="group">
    <div class="folder">
      <Icon name="folder" />
      <span class="body-large">{lines.folder}</span>
    </div>
  </div>
{/if}
{#if lines.modified !== null}
  <p class="modified label-medium medium">{lines.modified}</p>
{/if}

<style>
  .section-header {
    padding: 24px 16px 8px;
  }
  .folder {
    display: flex;
    align-items: center;
    gap: 16px;
    min-height: 56px;
    padding: 8px 16px;
    color: var(--on-surface);
  }
  .folder :global(.icon) {
    color: var(--on-surface-variant);
  }
  .folder span {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .modified {
    margin: 0;
    padding: 16px 16px 0;
  }
</style>
