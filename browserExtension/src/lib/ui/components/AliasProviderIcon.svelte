<script module lang="ts">
  // Keep Compose's logos as packaged files. Chromium and Safari only allow local image URLs.
  import addy from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_addyio.png?no-inline";
  import cloudflare from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_cloudflare.png?no-inline";
  import duckDuckGo from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_duckduckgo.png?no-inline";
  import fastmail from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_fastmail.png?no-inline";
  import firefoxRelay from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_firefox_relay.png?no-inline";
  import forwardEmail from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_forward_email.png?no-inline";
  import improvMx from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_improvmx.png?no-inline";
  import mailcow from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_mailcow.png?no-inline";
  import migadu from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_migadu.png?no-inline";
  import simpleLogin from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_simplelogin.png?no-inline";
  import stalwart from "../../../../../common/src/commonMain/composeResources/drawable-xhdpi/ic_logo_email_relay_stalwart.png?no-inline";

  // The app sends the alias provider’s service name separately from the user-defined label.
  const logos = new Map([
    ["addy.io", addy],
    ["Cloudflare Email Routing", cloudflare],
    ["DuckDuckGo", duckDuckGo],
    ["Fastmail", fastmail],
    ["Firefox Relay", firefoxRelay],
    ["Forward Email", forwardEmail],
    ["ImprovMX", improvMx],
    ["mailcow", mailcow],
    ["Migadu", migadu],
    ["SimpleLogin", simpleLogin],
    ["Stalwart", stalwart],
  ]);
</script>

<script lang="ts">
  import Icon from "./Icon.svelte";

  let { provider }: { provider: string } = $props();
  const src = $derived(logos.get(provider));
</script>

<span aria-hidden="true">
  {#if src}
    <img {src} alt="" width="24" height="24" draggable="false" />
  {:else}
    <Icon name="email" size={20} />
  {/if}
</span>

<style>
  span {
    display: grid;
    flex-shrink: 0;
    place-items: center;
    width: 32px;
    height: 32px;
    border-radius: calc(32px / 3);
    background: color-mix(in srgb, var(--surface-tint) 12%, transparent);
    color: var(--on-surface-variant);
  }

  img {
    object-fit: contain;
  }
</style>
