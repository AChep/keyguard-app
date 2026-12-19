// Runs inside a real document. Only the background's pending attempt and the
// desktop reply are simulated. The browser runner carries the attempt across navigation.
import { collectInputs, detectForms, isFillableType } from "../../src/lib/content/detect";
import { fillLogin, fillOtp } from "../../src/lib/content/fill";
import { browserLayout, fieldExposure } from "../../src/lib/content/guards";
import { TotpStepReporter } from "../../src/lib/content/totpStep";
import { PAGE_SCAN_MS, PageWatcher } from "../../src/lib/content/watch";
import { sameDocument, type OtpCase } from "./cases";

const shadowRootOf = (element: Element) => element.shadowRoot;
const layout = browserLayout(document, shadowRootOf);
const detect = { rendered: layout.rendered, shadowRootOf };
const wait = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

export async function password() {
  const [form] = detectForms(document, detect);
  if (!form?.currentPassword) throw new Error("Missing password step");
  const result = await fillLogin(form, { password: "fixture-only" }, (input) => fieldExposure(input, layout));
  if (!result.written.includes(form.currentPassword)) throw new Error("Password write failed");
  return crypto.randomUUID().replaceAll("-", "");
}

export async function challenge(fixture: OtpCase, attempt: string) {
  if (!document.hasFocus() || document.visibilityState !== "visible") throw new Error("Inactive fixture");
  const code = fixture.code ?? "012345";
  const stop = new AbortController();
  let requests = 0;
  let submitted = false;
  let resumed = false;
  let reported: number | null = null;
  let finished: number | null = null;
  const writes: EventTarget[] = [];
  document.addEventListener(
    "submit",
    (event) => {
      submitted = true;
      event.preventDefault();
    },
    true,
  );
  document.addEventListener("input", (event) => writes.push(event.composedPath()[0]!), true);

  const reporter = new TotpStepReporter({
    ...detect,
    layout,
    doc: document,
    signal: stop.signal,
    send: async (message) => {
      if (message.kind === "totp_pending") {
        resumed = true;
        return attempt;
      }
      if (message.kind !== "totp_step") return;
      requests++;
      reported = performance.now();
      if (message.step !== attempt || message.url !== location.href) throw new Error("Wrong attempt or URL");
      if (await reporter.fill(message.step, code)) finished = performance.now();
    },
  });
  const spa = sameDocument(fixture.flow);
  let resume = spa ? undefined : reporter.prepareResume();
  const watcher = new PageWatcher({
    shadowRootOf,
    found: () => {},
    debounceMs: PAGE_SCAN_MS,
    changed: (inputs, seen, settledMs) => {
      if (!inputs) return;
      if (resume && seen.some(isFillableType)) {
        void resume(Promise.resolve(true), settledMs);
        resume = undefined;
      }
      reporter.changed(seen, settledMs);
    },
  });
  const root = document.querySelector<HTMLElement>("main")!;
  const flow = fixture.flow;
  if (flow === "reveal") root.hidden = true;
  if (flow === "enable") root.querySelector("input")!.disabled = true;
  let start = performance.now();
  watcher.start(document);
  if (spa) {
    reporter.start(attempt);
    root.replaceChildren();
    // Let the password removal scan finish before the SPA mounts its next step.
    await wait(180);
    if (flow === "escape") document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
    start = performance.now();
    const host = flow === "shadow" ? root.appendChild(document.createElement("div")) : root;
    const container = flow === "shadow" || flow === "late-shadow" ? host.attachShadow({ mode: "open" }) : root;
    container.innerHTML = fixture.html;
  }
  const fields = collectInputs(document, detect);
  if (!fields.length) throw new Error("Empty fixture");
  const targets = fields.filter((field) => field.hasAttribute("data-code"));
  if (fixture.expect !== "reject" && !targets.length) throw new Error("No expected destination");
  const before = fields.map((field) => field.value);
  if (flow === "advance") targets.forEach((field, i) => field.addEventListener("input", () => targets[i + 1]?.focus()));
  if (flow === "reveal" || flow === "enable") {
    await wait(180);
    if (requests) throw new Error("Requested a code before reveal");
    start = performance.now();
    root.hidden = false;
    root.querySelector("input")!.disabled = false;
  }
  await wait(PAGE_SCAN_MS + 250);
  watcher.stop();
  stop.abort();
  if (!spa && !resumed) throw new Error("No pending lookup");
  if (!document.hasFocus()) throw new Error("Lost focus");
  const untouched = () => fields.every((field, i) => field.value === before[i]);
  const correct = () =>
    fields.every((field, i) => {
      const digit = targets.indexOf(field);
      return field.value === (digit < 0 ? before[i] : targets.length === 1 ? code : code[digit]);
    }) &&
    writes.length === targets.length &&
    targets.every((field, i) => field === writes[i] && field.isConnected);
  const timing = {
    requestMs: reported === null ? null : Math.round(reported - start),
    fillMs: finished === null ? null : Math.round(finished - start),
  };
  let verdict: string;
  if (submitted) verdict = "SUBMITTED";
  else if (requests > 1) verdict = "DUPLICATE";
  else if (fixture.expect !== "fill" && (requests || writes.length || !untouched())) verdict = "FALSE_POSITIVE";
  else if (fixture.expect === "reject") verdict = "REJECTED";
  else if (fixture.expect === "manual") {
    const form = detectForms(document, detect).find((form) => form.otp.includes(targets[0]!));
    if (form) await fillOtp(form, code, (input) => fieldExposure(input, layout), targets[0]);
    verdict = correct() && !submitted ? "MANUAL" : "MANUAL_FAILED";
  } else if (!requests) verdict = "MISSED";
  else verdict = finished !== null && correct() ? "FILLED" : "WRONG_FILL";
  return { verdict, requests, ...timing };
}
