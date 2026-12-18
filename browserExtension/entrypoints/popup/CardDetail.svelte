<script lang="ts">
  import { t } from "../../src/lib/i18n";
  import Avatar from "../../src/lib/ui/components/Avatar.svelte";
  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import ItemHeading from "../../src/lib/ui/components/ItemHeading.svelte";
  import ItemMetadata from "../../src/lib/ui/components/ItemMetadata.svelte";
  import { itemMetadata } from "../../src/lib/ui/itemDetails";
  import type { CardItem } from "../../src/lib/ui/popupItems";

  let { item }: { item: CardItem } = $props();
</script>

<ItemHeading name={item.name} account={item.details?.account}>
  <Avatar name={item.name} artwork={item.icon} size={48}
    ><span class="card-icon"><Icon name="credit_card" size={26} /></span></Avatar
  >
</ItemHeading>

<dl class="group fields">
  {#if item.brand && item.name !== item.brand}
    <div>
      <dt class="label-medium medium">{t("card_type")}</dt>
      <dd class="body-large"><bdi>{item.brand}</bdi></dd>
    </div>
  {/if}
  <div>
    <dt class="label-medium medium">{t("card_number")}</dt>
    <dd class="body-large"><bdi dir="ltr">•••• {item.last4}</bdi></dd>
  </div>
</dl>

{#if item.details}
  <ItemMetadata lines={itemMetadata(item.details)} />
{/if}

<style>
  .card-icon {
    width: 48px;
    height: 48px;
    border-radius: var(--shape-lg);
  }
  .fields {
    margin-top: 16px;
  }
  .fields > div {
    display: flex;
    flex-direction: column;
    justify-content: center;
    min-height: 60px;
    padding: 8px 16px;
  }
  dd {
    margin: 0;
    overflow-wrap: anywhere;
  }
</style>
