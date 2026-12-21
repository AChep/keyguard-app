<script lang="ts">
  import { invitationMatrix } from "@keyguard/browser-shared/qr";
  import { onMount } from "svelte";
  import { browser } from "wxt/browser";
  import type { ShareStatus } from "@keyguard/browser-shared/fill";
  import { t } from "../../src/lib/i18n";

  import Icon from "../../src/lib/ui/components/Icon.svelte";
  import Logo from "../../src/lib/ui/components/Logo.svelte";
  import LoadingIndicator from "../../src/lib/ui/components/LoadingIndicator.svelte";
  import Wordmark from "../../src/lib/ui/components/Wordmark.svelte";
  import type { MenuPhoneStatus } from "../../src/lib/page/messages";
  import { phoneTimer } from "../../src/lib/ui/phone";

  type SetupStatus = ShareStatus & Pick<MenuPhoneStatus, "deadline">;
  let disconnected = $state(false);
  let status = $state.raw<SetupStatus>({ stage: "connecting", seconds: 0 });
  let digits = $state("");
  let canvas = $state<HTMLCanvasElement>();
  const port = browser.runtime.connect({ name: "phone" });
  onMount(() => {
    port.onMessage.addListener((state: SetupStatus) => {
      if (state.stage !== "code") digits = "";
      status = state;
    });
    port.onDisconnect.addListener(() => {
      disconnected = true;
      digits = "";
      status = { stage: "ended", seconds: 0 };
    });
    return () => port.disconnect();
  });

  const invite = $derived(status.invitation);
  $effect(() => {
    if (!canvas || !invite) return;
    const image = canvas;
    const data = invitationMatrix(invite);
    const size = data.length + 8;
    image.height = image.width = size * 5;
    const context = image.getContext("2d")!;
    context.scale(5, 5);
    context.fillStyle = "white";
    context.fillRect(0, 0, size, size);
    context.fillStyle = "black";
    data.forEach((row, y) =>
      row.forEach((pixel, x) => {
        if (pixel) context.fillRect(x + 4, y + 4, 1, 1);
      }),
    );
    return () => context.clearRect(0, 0, size, size);
  });

  const stage = $derived(status.stage);
  const active = $derived(stage === "ready" || stage === "pending");
  const terminal = $derived(stage === "failed" || stage === "ended");
  const titles = {
    connecting: "browser_extension_phone_connecting_title",
    scan: "browser_extension_phone_scan_title",
    code: "browser_extension_phone_code_title",
    confirm: "browser_extension_phone_confirm_title",
    ready: "browser_extension_phone_connected_title",
    pending: "browser_extension_phone_pending_title",
    failed: "browser_extension_phone_failed_title",
    ended: "phone_share_ended_title",
  } as const;

  const grouped = $derived(digits.length <= 3 ? digits : digits.slice(0, 3) + " " + digits.slice(3));

  // Keep the selection in the same place when inserting the visual group separator.
  function inputCode(field: HTMLInputElement) {
    const value = field.value;
    const caret = field.selectionStart ?? value.length;
    const position = value.slice(0, caret).replace(/\s/g, "").length;
    const next = value.replace(/\s/g, "");
    if (/^\d{0,6}$/.test(next)) digits = next;
    field.value = grouped;
    const offset = position + (position > 3 ? 1 : 0);
    field.setSelectionRange(offset, offset);
  }

  function confirm(event: SubmitEvent) {
    event.preventDefault();
    if (stage !== "code" || digits.length !== 6) return;
    port.postMessage(digits);
    digits = "";
  }

  function renew() {
    digits = "";
    status = { stage: "connecting", seconds: 0 };
    port.postMessage("new");
  }

  function closeTab() {
    digits = "";
    window.close();
  }
</script>

{#snippet countdown()}
  {#if status.seconds > 0 && !terminal}
    <p class="timer label-large">
      <Icon name="schedule" size={16} />{phoneTimer(status.seconds, stage === "scan" ? "code" : status.deadline)}
    </p>
  {/if}
{/snippet}

<main>
  <section class:split={stage === "scan"} aria-labelledby="heading">
    <div class="lead">
      <div class="brand"><Logo size={34} /><Wordmark /></div>
      {#if stage === "connecting"}
        <LoadingIndicator label={t("loading")} size={56} />
      {:else if active || terminal}
        <span class="device" class:failed={stage === "failed"}>
          <Icon name={stage === "failed" ? "error_outline" : "smartphone"} size={32} />
        </span>
      {/if}
      <h1 id="heading" class="headline-small" aria-live="polite">{t(titles[stage])}</h1>
      {#if stage === "scan"}
        <p class="body-large">{t("browser_extension_phone_scan_text")}</p>
        <div class="safety body-medium">
          <Icon name="warning_amber" />
          <p>{t("browser_extension_phone_scan_warning")}</p>
        </div>
        <p class="via body-small"><Icon name="link" size={16} />{t("vault_share_relay_note")}</p>
      {:else if stage === "code"}
        <form id="verify" onsubmit={confirm}>
          <input
            aria-labelledby="heading"
            dir="ltr"
            inputmode="numeric"
            autocomplete="off"
            spellcheck="false"
            value={grouped}
            oninput={(event) => inputCode(event.currentTarget)}
            {@attach (field) => {
              field.focus();
            }}
          />
        </form>
      {:else if stage === "confirm"}
        <p class="body-large">{t("browser_extension_phone_confirm_text")}</p>
        <div class="linear-progress"></div>
      {:else if active}
        <p class="body-large">
          {t(stage === "ready" ? "browser_extension_phone_connected_text" : "browser_extension_phone_pending_text")}
        </p>
        {#if stage === "pending"}<div class="linear-progress"></div>{/if}
        <p class="note body-medium">{t("browser_extension_phone_close_tab_note")}</p>
      {:else if disconnected}
        <p class="body-large">{t("browser_extension_phone_disconnected_text")}</p>
      {:else if stage === "failed"}
        <p class="body-large">{t("phone_share_failed_text")}</p>
      {/if}
    </div>
    <div class="controls">
      {#if stage === "scan" && invite}
        <canvas bind:this={canvas} aria-label={t("browser_extension_phone_scan_title")}></canvas>
      {/if}
      {@render countdown()}
      <div class="actions">
        {#if active}
          <button class="btn btn-text" onclick={() => port.postMessage("end")}
            >{t("phone_share_end_access_button")}</button
          >
          <button class="btn btn-filled" onclick={closeTab}
            ><Icon name="close" />{t("browser_extension_phone_close_tab_button")}</button
          >
        {:else if terminal}
          <button class="btn" class:btn-text={!disconnected} class:btn-filled={disconnected} onclick={closeTab}
            >{t("browser_extension_phone_close_tab_button")}</button
          >
          {#if !disconnected}
            <button class="btn btn-filled" onclick={renew}
              ><Icon name="refresh" />{t("browser_extension_phone_new_code_button")}</button
            >
          {/if}
        {:else}
          {#if stage === "scan"}
            <button class="btn btn-tonal btn-xs" onclick={renew}
              ><Icon name="refresh" />{t("browser_extension_phone_new_code_button")}</button
            >
          {/if}
          <button class="btn btn-text" class:btn-xs={stage === "scan"} onclick={closeTab}>{t("cancel")}</button>
          {#if stage === "code"}
            <button class="btn btn-filled" type="submit" form="verify" disabled={digits.length !== 6}
              ><Icon name="check" />{t("browser_extension_confirm_button")}</button
            >
          {/if}
        {/if}
      </div>
    </div>
  </section>
</main>

<style>
  main,
  .lead,
  .controls,
  .brand,
  .actions,
  .via,
  .timer,
  .safety,
  .device {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
  }
  main {
    min-height: 100vh;
    padding: clamp(8px, 3vw, 24px);
  }
  h1,
  p {
    margin: 0;
  }
  h1 {
    text-wrap: balance;
  }
  section {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 20px;
    width: min(100%, 480px);
    background: var(--surface-container-low);
    border-radius: var(--shape-xl);
    padding: clamp(12px, 4vw, 32px);
    text-align: center;
    overflow-wrap: anywhere;
  }
  .lead,
  .controls {
    flex-direction: column;
    gap: 14px;
    min-width: 0;
  }
  .brand {
    gap: 10px;
    margin-bottom: 10px;
  }
  .safety {
    align-items: flex-start;
    gap: 10px;
    padding: 12px 14px;
    border-radius: var(--shape-md);
    background: var(--surface-container-high);
    text-align: start;
  }
  .safety,
  .via,
  .timer,
  .note {
    color: var(--on-surface-variant);
  }
  .safety :global(svg),
  .via :global(svg) {
    color: var(--primary);
    flex-shrink: 0;
  }
  .timer {
    font-variant-numeric: tabular-nums;
  }
  .device {
    height: 64px;
    width: 64px;
    border-radius: var(--shape-lg);
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .failed {
    background: var(--error-container);
    color: var(--on-error-container);
  }
  .actions {
    flex-wrap: wrap;
  }
  .btn {
    white-space: normal;
    max-width: 100%;
    height: auto;
    min-height: var(--btn-height);
  }
  .linear-progress {
    width: min(208px, 100%);
  }
  canvas {
    max-width: 100%;
    height: auto;
    image-rendering: pixelated;
    border-radius: var(--shape-lg);
    box-shadow: 0 0 0 1px var(--surface-container-highest);
  }
  form {
    max-width: 100%;
  }
  input {
    max-width: 100%;
    width: 8em;
    padding: 12px 0 12px 0.15em;
    font: clamp(22px, 6vw, 32px) var(--font-mono);
    letter-spacing: 0.15em;
    word-spacing: 0.12em;
    text-align: center;
    border: 2px solid var(--outline);
    border-radius: var(--shape-lg);
    background: var(--surface);
    color: var(--on-surface);
  }
  input:focus {
    border-color: var(--primary);
  }
  @media (min-width: 760px) {
    .split {
      grid-template-columns: minmax(0, 1fr) 307px;
      align-items: center;
      gap: 44px;
      width: min(100%, 760px);
      text-align: start;
    }
    .split .lead {
      align-items: flex-start;
    }
  }
</style>
