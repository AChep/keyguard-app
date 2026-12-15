<script lang="ts">
  import type { Snippet } from "svelte";

  let { name, account, children }: { name: string; account?: string; children: Snippet } = $props();
</script>

<header class="header">
  {@render children()}
  <div class="titles">
    <h2 class="title-large name">{name}</h2>
    {#if account}<p class="body-medium account">{account}</p>{/if}
  </div>
</header>

<style>
  .header {
    display: flex;
    align-items: center;
    gap: 16px;
  }

  .titles {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-width: 0;
  }

  .name {
    display: -webkit-box;
    margin: 0;
    overflow: hidden;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    overflow-wrap: anywhere;
  }

  .account {
    margin: 0;
    overflow: hidden;
    color: color-mix(in srgb, var(--on-surface) var(--text-medium-alpha), transparent);
    text-overflow: ellipsis;
    white-space: nowrap;
  }
</style>
