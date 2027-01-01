// Only bundled for the standalone GitHub Pages receiver. No extension APIs.
import { invitationMatrix } from "@keyguard/browser-shared/qr";
import { loadNoise } from "@keyguard/browser-shared/wasm";
import { WebReceiver, type Received } from "@keyguard/browser-shared/receive";

const node = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const start = node<HTMLButtonElement>("start");
const verify = node<HTMLButtonElement>("verify");
const code = node<HTMLInputElement>("pairing-digits");
const qr = node<HTMLCanvasElement>("qr");
const illustration = node("illustration");
const scenes = illustration.querySelectorAll<SVGGElement>("[data-scene]");
const meter = node("meter");
const progress = node<HTMLProgressElement>("progress");
const status = node("status");
const values = node("values");
const title = node("title");
const instructions = node("instructions");
const initialInstructions = instructions.textContent;
const urls = new Set<string>();
const masks = new Set<() => void>();
let session: WebReceiver | undefined;
let item: Received | undefined;
let issued = 0;
let epoch = 0;
let mark = 0;
let timer: ReturnType<typeof setInterval> | undefined;
const lifetime = 300_000;
const allowed =
  window.self === window.top &&
  isSecureContext &&
  (location.origin === "https://keyguard.dev" || ["localhost", "127.0.0.1", "[::1]"].includes(location.hostname));

function time(ms: number) {
  const seconds = Math.max(0, Math.ceil(ms / 1000));
  return Math.floor(seconds / 60) + ":" + String(seconds % 60).padStart(2, "0");
}

function draw(text: string) {
  const data = invitationMatrix(text);
  qr.width = qr.height = (data.length + 8) * 6;
  const ctx = qr.getContext("2d")!;
  ctx.scale(6, 6);
  ctx.fillStyle = "white";
  ctx.fillRect(0, 0, data.length + 8, data.length + 8);
  ctx.fillStyle = "black";
  data.forEach((row, y) =>
    row.forEach((pixel, x) => {
      if (pixel) ctx.fillRect(x + 4, y + 4, 1, 1);
    }),
  );
}

function showScene(name: "start" | "connecting" | "scan" | "code" | "confirm" | "ready" | "preparing" | "receiving") {
  node("guide").hidden = name !== "start";
  illustration.classList.toggle("hidden", name === "start" || name === "scan");
  for (const scene of scenes) scene.classList.toggle("hidden", scene.dataset.scene !== name);
}

function showProgress(label: string, percent?: number) {
  meter.hidden = !label;
  node("progress-label").textContent = label;
  node("percent").textContent = percent === undefined ? "" : percent + "%";
  if (percent === undefined) progress.removeAttribute("value");
  else progress.value = percent;
}

function update() {
  if (!session) return;
  const { stage, seconds, invitation } = session.status;
  if (stage === "failed" || stage === "ended") {
    reset(stage === "failed" ? "Connection ended. Check the code and try again." : "Transfer ended.");
    return;
  }
  const text = {
    connecting: ["Connecting…", "Keep this tab open while Keyguard establishes the secure connection."],
    scan: [
      "Scan with Keyguard",
      "On your phone, open the vault, tap More, then Send to another device. Scan this QR code with the in-app camera.",
    ],
    code: [
      "Verify the connection",
      "Enter the six digits shown on your phone. Never enter your app password on this page.",
    ],
    confirm: ["Confirm on your phone", "Code accepted. Confirm the connection in Keyguard to continue."],
    ready: [
      "Choose what to send",
      "Select an item and review its fields and attachments on your phone. Keep this page open.",
    ],
    pending: ["Receiving your item", "Keep the sharing screen open on your phone until the transfer finishes."],
  } as const;
  const [heading, description] = text[stage];
  if (title.textContent !== heading) {
    title.textContent = heading;
    instructions.textContent = description;
    node("digits").hidden = verify.hidden = stage !== "code";
    qr.hidden = stage !== "scan";
    if (stage !== "pending") showScene(stage);
    qr.width = 0;
    code.value = "";
    verify.disabled = true;
    if (invitation) draw(invitation);
    if (stage === "code") code.focus();
    else title.focus();
  }
  if (stage === "pending") {
    const percent = session.progress;
    showScene(percent === undefined ? "preparing" : "receiving");
    showProgress(percent === undefined ? "Preparing on phone…" : "Receiving data", percent);
  } else {
    showProgress(stage === "connecting" ? "Connecting…" : "");
  }
  status.textContent = time(seconds * 1000) + " remaining";
}

function reset(message: string) {
  issued++;
  const previous = session;
  session = undefined;
  previous?.end();
  if (timer !== undefined) clearInterval(timer);
  for (const url of urls) URL.revokeObjectURL(url);
  urls.clear();
  masks.clear();
  values.replaceChildren();
  item?.files.forEach(({ data }) => data.fill(0));
  item = undefined;
  code.value = "";
  qr.width = 0;
  showProgress("");
  for (const id of ["digits", "qr", "verify", "cancel", "result"]) node(id).hidden = true;
  showScene("start");
  node("flow").hidden = start.hidden = false;
  start.disabled = !allowed;
  title.textContent = "Receive from your phone";
  instructions.textContent = initialInstructions;
  node("feedback").textContent = "";
  status.textContent = message;
}

async function open() {
  if (!allowed || start.disabled || session || item) return;
  const attempt = ++issued;
  start.disabled = true;
  start.hidden = true;
  node("cancel").hidden = false;
  showScene("connecting");
  showProgress("Loading receiver…");
  status.textContent = "Loading secure receiver…";
  try {
    const noise = await loadNoise(async () => {
      const response = await fetch("./assets/keyguard_crypto.wasm", { credentials: "omit" });
      if (!response.ok) throw new Error("Wasm unavailable");
      return { wasmBinary: await response.arrayBuffer() };
    });
    if (attempt !== issued) return;
    session = new WebReceiver(noise, update, display);
    update();
    await session.open(() => new WebSocket("wss://relay.keyguard.dev/v1/ws"));
  } catch {
    if (attempt === issued) reset("Could not start. Check your connection and enable WebAssembly.");
  }
}

function remaining() {
  return lifetime - Math.max(performance.now() - mark, Date.now() - epoch);
}

function tick() {
  if (!item) return;
  if (remaining() <= 0) reset("Item cleared.");
  else node("expiry").textContent = "Clears in " + time(remaining());
}

function button(text: string, action: () => void) {
  const b = document.createElement("button");
  b.className = "plain";
  b.textContent = text;
  b.onclick = () => {
    tick();
    if (item && !document.hidden) action();
  };
  return b;
}

function line(label: string) {
  const row = document.createElement("div");
  row.className = "line";
  const text = document.createElement("div");
  const heading = document.createElement("strong");
  heading.textContent = label;
  const output = document.createElement("output");
  text.append(heading, output);
  row.append(text);
  values.append(row);
  return { row, output };
}

function download(name: string, data: Uint8Array<ArrayBuffer>) {
  const link = document.createElement("a");
  const url = URL.createObjectURL(new Blob([data], { type: "application/octet-stream" }));
  urls.add(url);
  link.href = url;
  link.download = name;
  link.click();
  setTimeout(() => {
    URL.revokeObjectURL(url);
    urls.delete(url);
  }, 30_000);
}

function display(result: Received) {
  item = result;
  mark = performance.now();
  epoch = Date.now();
  node("flow").hidden = true;
  node("result").hidden = false;
  for (const { label, value } of result.fields) {
    const { row, output } = line(label);
    let shown = false;
    const mask = () => {
      output.textContent = "••••••";
      reveal.textContent = "Reveal";
      shown = false;
    };
    const reveal = button("Reveal", () => {
      if (shown) return mask();
      output.textContent = value;
      reveal.textContent = "Hide";
      shown = true;
    });
    mask();
    masks.add(mask);
    const copy = button("Copy", () => {
      const feedback = (text: string) => {
        if (item === result) node("feedback").textContent = text;
      };
      void navigator.clipboard.writeText(value).then(
        () => feedback("Copied to clipboard."),
        () => feedback("Clipboard unavailable. Reveal the field and copy it manually."),
      );
    });
    if (!navigator.clipboard) copy.hidden = true;
    row.append(reveal, copy);
  }
  const names = new Set<string>();
  for (const { name, data } of result.files) {
    const safe =
      name
        .replace(/[\\/:*?"<>|\p{Cc}\p{Cf}]/gu, "_")
        .replace(/^[. ]+|[. ]+$/g, "")
        .slice(0, 160) || "attachment";
    let filename = safe;
    for (let n = 2; names.has(filename.toLowerCase()); n++) filename = n + "-" + safe;
    names.add(filename.toLowerCase());
    const { row, output } = line(filename);
    output.textContent = data.length.toLocaleString() + " bytes";
    row.append(button("Download", () => download(filename, data)));
  }
  tick();
  timer = setInterval(tick, 1000);
  node("received").focus();
}

start.onclick = () => void open();
code.oninput = () => {
  verify.disabled = !/^\d{6}$/.test(code.value);
};
code.onkeydown = (event) => {
  if (event.key === "Enter") verify.click();
};
verify.onclick = () => {
  try {
    session?.confirm(code.value);
  } catch {
    reset("Could not verify the connection.");
  }
  code.value = "";
};
node("cancel").onclick = () => reset("Transfer canceled.");
node("clear").onclick = () => reset("Item cleared.");
window.addEventListener("pagehide", () => reset("Session ended."));
window.addEventListener("pageshow", (event) => {
  if (event.persisted) reset("Session ended.");
});
document.addEventListener("visibilitychange", () => {
  masks.forEach((mask) => mask());
  tick();
  if (session) update();
});
reset(allowed ? "Only use a computer you trust." : "Open https://keyguard.dev/receive/ directly in a browser tab.");
