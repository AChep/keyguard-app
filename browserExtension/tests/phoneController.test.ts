import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { Browser } from "wxt/browser";
import { fakeBrowser } from "wxt/testing/fake-browser";
import { PhoneController } from "../src/lib/background/phoneController";
import { FakePort, LOGIN_ORIGIN, LOGIN_URL, pageSender, settle, setup } from "./support/pages";

vi.mock("@keyguard/browser-shared/fill", () => ({
  PhoneSession: class {
    readonly signal = { aborted: false };
    status = { stage: "scan", seconds: 120, invitation: "only-for-setup" };
    deadlineKind = "setup";
    constructor(
      _noise: unknown,
      private readonly changed: () => void,
    ) {}
    async open() {}
    confirm() {
      this.status.stage = "ready";
      this.changed();
    }
    end() {
      this.signal.aborted = true;
      this.status.stage = "ended";
      this.changed();
    }
  },
}));

beforeEach(() => fakeBrowser.reset());
afterEach(() => vi.restoreAllMocks());

async function connected(scheme = "chrome-extension") {
  const { pages } = setup();
  const runtime = { loadNoise: vi.fn(), keepAlive: vi.fn() };
  const controller = new PhoneController(pages, runtime);
  expect(controller.busy).toBe(false);
  const fill = vi.spyOn(pages, "fillFromPhone").mockResolvedValue(true);
  const tab = { id: 7, url: LOGIN_URL, incognito: false } as Browser.tabs.Tab;
  // Select the promise overloads of the browser APIs.
  const tabs: {
    query(info: Browser.tabs.QueryInfo): Promise<Browser.tabs.Tab[]>;
    create(info: Browser.tabs.CreateProperties): Promise<Browser.tabs.Tab>;
    update(id: number, info: Browser.tabs.UpdateProperties): Promise<Browser.tabs.Tab | undefined>;
  } = fakeBrowser.tabs;
  vi.spyOn(tabs, "query").mockResolvedValue([tab]);
  vi.spyOn(tabs, "create").mockResolvedValue({ ...tab, id: 8 });
  vi.spyOn(tabs, "update").mockResolvedValue({ ...tab, id: 8 });
  const connect = (path = "/popup.html") => {
    const port = new FakePort("phone", {
      ...pageSender(path, 8),
      url: `${scheme}://fixture${path}`,
      id: fakeBrowser.runtime.id,
      frameId: 0,
    });
    controller.connect(port as unknown as Browser.runtime.Port);
    return port;
  };
  const popup = connect();
  // Merely opening the toolbar or navigating to the setup URL cannot start a session.
  expect(connect("/phone.html").disconnected).toBe(true);
  expect(runtime.loadNoise).not.toHaveBeenCalled();
  await controller.start();
  const setupTab = connect("/phone.html");
  expect(controller.busy).toBe(true);
  await settle();
  expect(runtime.loadNoise).toHaveBeenCalledOnce();
  expect(controller.busy).toBe(true);
  expect(setupTab.posted.at(-1)).toMatchObject({ stage: "scan", invitation: "only-for-setup" });
  expect(popup.posted.at(-1)).toEqual({ stage: "setup", seconds: 0 });
  setupTab.emit("012345");
  expect(popup.posted.at(-1)).toEqual({ stage: "ready", seconds: 120, deadline: "setup" });
  return { popup, connect, fill, tab, controller, setupTab };
}

const request = { fill: 7, origin: LOGIN_ORIGIN };
const results = (port: FakePort) => port.posted.filter((event) => event.kind === "phone_result");

it.each(["chrome-extension", "moz-extension", "safari-web-extension"])(
  "keeps the %s session alive after the setup tab closes until access ends",
  async (scheme) => {
    const { controller, popup, setupTab } = await connected(scheme);
    setupTab.close();
    expect(controller.busy).toBe(true);
    popup.emit("end");
    expect(controller.busy).toBe(false);
  },
);

it.each([true, false])("reports a fill result only to its requesting popup (filled=%s)", async (filled) => {
  const { popup, connect, fill } = await connected();
  const other = connect();
  fill.mockResolvedValueOnce(filled);
  popup.emit(request);
  await settle();
  expect(fill).toHaveBeenCalledOnce();
  expect(results(popup)).toEqual([{ kind: "phone_result", tabId: 7, origin: LOGIN_ORIGIN, filled }]);
  expect(results(other)).toEqual([]);
  expect(results(connect())).toEqual([]);
  popup.emit("end");
  expect(other.posted.at(-1)).toEqual({ stage: "setup", seconds: 0 });
});

it("rejects a different tab or origin and a private tab before requesting a fill", async () => {
  const { popup, fill, tab } = await connected();
  popup.emit({ ...request, fill: 9 });
  await settle();
  popup.emit({ ...request, origin: "https://elsewhere.example" });
  await settle();
  tab.incognito = true;
  popup.emit(request);
  await settle();
  expect(fill).not.toHaveBeenCalled();
});

it("discards a pending result if the page navigates", async () => {
  const { popup, fill, tab } = await connected();
  const updates = vi.spyOn(fakeBrowser.tabs.onUpdated, "addListener");
  fill.mockImplementationOnce(async () => {
    updates.mock.calls.at(-1)?.[0](7, { status: "loading" }, tab);
    return false;
  });
  popup.emit(request);
  await settle();
  expect(fill).toHaveBeenCalledOnce();
  expect(fill.mock.calls[0]![2].aborted).toBe(true);
  expect(results(popup)).toEqual([]);
});
