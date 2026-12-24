<script lang="ts">
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import ItemHeading from "../../src/lib/ui/components/ItemHeading.svelte";
  import { identityLabels, sectionLabel } from "../../src/lib/ui/identityLabels";
  import type { IdentityItem } from "../../src/lib/ui/popupItems";

  let { item }: { item: IdentityItem } = $props();
</script>

<ItemHeading name={item.name} account={item.details?.account}>
  <span class="tile primary"><Icon name="person_outline" size={26} /></span>
</ItemHeading>
<dl class="group">
  <dt class="label-medium medium">{sectionLabel(item.mode)}</dt>
  <dd class="body-large">{identityLabels(item.available)}</dd>
</dl>
{#if item.details?.folder}
  <p class="body-medium medium"><Icon name="folder" size={18} /> <bdi>{item.details.folder}</bdi></p>
{/if}

<style>
  dl {
    margin-top: 16px;
    padding: 12px 16px;
  }
  dd {
    margin: 4px 0 0;
    overflow-wrap: anywhere;
  }
  p {
    display: flex;
    gap: 8px;
    align-items: center;
    overflow-wrap: anywhere;
  }
</style>
