<!--
  The avatar of an item, as the app's AvatarBuilder (PasswordFilterItem.kt) and
  VaultItemIcon2 (VaultListItem.kt): a rounded square with the site's icon in a
  circle, or a monogram when there is no icon or it fails to load. Decorative.
-->
<script lang="ts">
  import type { Snippet } from "svelte";
  import type { BrowserItemIcon } from "../../protocol/messages";
  import { fromBase64 } from "@keyguard/browser-shared/bytes";
  import { entryIcon } from "../entryIcons";
  import { initials, monogramAccent } from "../avatar";

  interface Props {
    /** The item's name: the monogram's initials and color. */
    name: string;
    /** The URL of the site's icon. */
    icon?: string | null;
    artwork?: BrowserItemIcon | null;
    /** A card, key or action keeps its own default tile. */
    children?: Snippet;
    /** The size in pixels. */
    size?: number;
  }

  let { name, icon = null, artwork, children, size = 36 }: Props = $props();

  // The icon that failed to load, so that a new one gets its chance.
  let failed = $state<string | null>(null);
  const showIcon = $derived(icon !== null && icon !== "" && failed !== icon);
  const symbol = $derived(entryIcon(artwork?.predefined));
  // A refreshed row can contain the same bad image. Retry only when the bytes change.
  const source = $derived(artwork?.png);
  let png = $derived(source);

  // Decode locally without a URL, an image request or an exception to the page CSP.
  function draw(node: HTMLCanvasElement, text: string) {
    let active = true;
    async function paint() {
      const bytes = fromBase64(text);
      if (!bytes) throw new Error();
      const image = await createImageBitmap(new Blob([new Uint8Array(bytes)], { type: "image/png" }));
      try {
        if (!active) return;
        node.width = image.width;
        node.height = image.height;
        const context = node.getContext("2d");
        if (!context) throw new Error();
        context.drawImage(image, 0, 0);
      } finally {
        image.close();
      }
    }
    void paint().catch(() => {
      if (active) png = undefined;
    });
    return {
      destroy() {
        active = false;
        node.width = 0;
      },
    };
  }
</script>

{#if png}
  <span class="avatar site" style:--avatar-size="{size}px" aria-hidden="true">
    {#key png}<canvas use:draw={png}></canvas>{/key}
  </span>
{:else if symbol}
  <span
    class="avatar monogram"
    style:--avatar-size="{size}px"
    style:--avatar-accent={monogramAccent(name)}
    aria-hidden="true"
  >
    <svg
      width={size * 0.6}
      height={size * 0.6}
      viewBox="0 0 24 24"
      class:mirror={symbol.mirror}
      fill={symbol.stroke ? "none" : "currentColor"}
      stroke={symbol.stroke ? "currentColor" : "none"}
      stroke-width="2"
      stroke-linecap="round"
      stroke-linejoin="round"
    >
      <path d={symbol.path} />
    </svg>
  </span>
{:else if children}
  {@render children()}
{:else if showIcon}
  <span class="avatar site" style:--avatar-size="{size}px" aria-hidden="true">
    <img
      src={icon}
      alt=""
      referrerpolicy="no-referrer"
      decoding="async"
      draggable="false"
      onerror={() => (failed = icon)}
    />
  </span>
{:else}
  <span
    class="avatar monogram"
    style:--avatar-size="{size}px"
    style:--avatar-accent={monogramAccent(name)}
    aria-hidden="true"
  >
    <span class="circle">{initials(name)}</span>
  </span>
{/if}

<style>
  .avatar {
    display: flex;
    flex-shrink: 0;
    align-items: center;
    justify-content: center;
    width: var(--avatar-size);
    height: var(--avatar-size);
    overflow: hidden;
    border-radius: calc(var(--avatar-size) / 3);
    user-select: none;
  }

  /* The app's 8dp tonal elevation: the surface tint at about 12%. */
  .site {
    background: color-mix(in srgb, var(--surface-tint) 12%, transparent);
  }

  .mirror:dir(rtl) {
    transform: scaleX(-1);
  }

  canvas,
  img {
    display: block;
    width: calc(var(--avatar-size) * 10 / 12);
    height: calc(var(--avatar-size) * 10 / 12);
    border-radius: 50%;
    object-fit: cover;
  }

  /* The accent under the background at 25%. */
  .monogram {
    background: color-mix(in srgb, var(--avatar-accent) 75%, var(--background));
    color: var(--on-surface);
  }

  .circle {
    display: flex;
    align-items: center;
    justify-content: center;
    width: calc(var(--avatar-size) * 10 / 12);
    height: calc(var(--avatar-size) * 10 / 12);
    overflow: hidden;
    border-radius: 50%;
    background: rgb(255 255 255 / 0.1);
    font-family: var(--font-sans);
    font-size: calc(var(--avatar-size) * 0.39);
    font-weight: 700;
    line-height: 1;
    letter-spacing: 0;
    white-space: nowrap;
  }
</style>
