<script lang="ts">
  import { t } from "../../i18n";
  import { openHandlers, type OpenLink } from "../links";
  import Icon from "./Icon.svelte";

  let { url, onopen, disabled = false }: { url: URL; onopen: OpenLink; disabled?: boolean } = $props();
  const label = $derived(t("browser_extension_open_new_tab") + " · " + url.href);
</script>

<button type="button" class="icon-btn" {disabled} title={label} aria-label={label} {...openHandlers(url, onopen)}>
  <Icon name="open_in_new" size={18} />
</button>

<style>
  .icon-btn {
    --icon-btn-size: 34px;
  }
</style>
