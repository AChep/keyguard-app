import { describe, expect, it } from "vitest";
import {
  browserName,
  extensionOrigin,
  extensionPageOrigin,
  extensionPageOrigins,
  prologueOrigin,
} from "../src/lib/util/browserInfo";

const CHROMIUM_ID = "ngjnjkolmoemeghbpilkeiimhacfmkdp";
const chromium = { id: CHROMIUM_ID, getURL: () => `chrome-extension://${CHROMIUM_ID}/` };
const firefox = { id: "browser@keyguard.dev", getURL: () => "moz-extension://0b5a3e3c-5d2e-4bfa-9c1e-1b2c3d4e5f60/" };
const safari = {
  id: "com.artemchep.keyguard.safari (ABCDE12345)",
  getURL: () => "safari-web-extension://0B5A3E3C-5D2E-4BFA-9C1E-1B2C3D4E5F60/",
};

describe("extensionPageOrigin", () => {
  it("is the scheme and the host, also of a scheme the URL standard doesn't know", () => {
    expect(extensionPageOrigin("safari-web-extension://0B5A3E3C-5D2E/inline-menu.html")).toBe(
      "safari-web-extension://0B5A3E3C-5D2E",
    );
    expect(extensionPageOrigin(`chrome-extension://${CHROMIUM_ID}/`)).toBe(`chrome-extension://${CHROMIUM_ID}`);
    expect(extensionPageOrigin("moz-extension://uuid")).toBe("moz-extension://uuid");
    expect(extensionPageOrigin("about:blank")).toBeNull();
  });
});

describe("extensionPageOrigins", () => {
  it("adds the stable origin only for a dynamic Chromium URL", () => {
    const stable = `chrome-extension://${CHROMIUM_ID}`;
    const dynamic = "chrome-extension://3f1c9e0a-dynamic";
    expect(extensionPageOrigins({ ...chromium, getURL: () => dynamic + "/" })).toEqual([dynamic, stable]);
    expect(extensionPageOrigins(chromium)).toEqual([stable]);
    expect(extensionPageOrigins(firefox)).toEqual(["moz-extension://0b5a3e3c-5d2e-4bfa-9c1e-1b2c3d4e5f60"]);
    expect(extensionPageOrigins(safari)).toEqual(["safari-web-extension://0B5A3E3C-5D2E-4BFA-9C1E-1B2C3D4E5F60"]);
  });
});

describe("prologueOrigin", () => {
  it("over native messaging, is the origin the browser passes to the host", () => {
    expect(prologueOrigin("native", chromium, "ignored", false)).toBe(`chrome-extension://${CHROMIUM_ID}/`);
    expect(prologueOrigin("native", firefox, "ignored", false)).toBe("browser@keyguard.dev");
  });

  it("over WebSocket, is the upgrade's Origin", () => {
    expect(prologueOrigin("websocket", chromium, `chrome-extension://${CHROMIUM_ID}`, false)).toBe(
      `chrome-extension://${CHROMIUM_ID}`,
    );
    const moz = "moz-extension://0b5a3e3c-5d2e-4bfa-9c1e-1b2c3d4e5f60";
    expect(prologueOrigin("websocket", firefox, moz, false)).toBe(moz);
  });

  it("over WebSocket on Safari, is a constant, whatever origin this launch has", () => {
    expect(
      prologueOrigin("websocket", safari, "safari-web-extension://0B5A3E3C-5D2E-4BFA-9C1E-1B2C3D4E5F60", true),
    ).toBe("safari-web-extension://");
    expect(prologueOrigin("websocket", safari, "safari-web-extension://6e1f7a1b", true)).toBe(
      "safari-web-extension://",
    );
  });
});

describe("extensionOrigin", () => {
  it("is chrome-extension://<id>/ on Chromium browsers", () => {
    const id = "ngjnjkolmoemeghbpilkeiimhacfmkdp";
    expect(extensionOrigin({ id, getURL: () => `chrome-extension://${id}/` })).toBe(`chrome-extension://${id}/`);
  });

  it("is the add-on ID on Firefox", () => {
    const runtime = {
      id: "browser@keyguard.dev",
      getURL: () => "moz-extension://0b5a3e3c-5d2e-4bfa-9c1e-1b2c3d4e5f60/",
    };
    expect(extensionOrigin(runtime)).toBe("browser@keyguard.dev");
  });
});

describe("browserName", () => {
  it.each([
    ["Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0", undefined, "Firefox"],
    [
      "Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/142.0.0.0 Safari/537.36 Edg/142.0.0.0",
      undefined,
      "Microsoft Edge",
    ],
    ["Mozilla/5.0 (Macintosh) AppleWebKit/537.36 Chrome/142.0.0.0 Safari/537.36", ["Brave", "Chromium"], "Brave"],
    [
      "Mozilla/5.0 (Macintosh) AppleWebKit/537.36 Chrome/142.0.0.0 Safari/537.36",
      ["Google Chrome", "Chromium"],
      "Google Chrome",
    ],
    ["Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/142.0.0.0 Safari/537.36", ["Chromium"], "Chromium"],
    ["Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/142.0.0.0 Safari/537.36", undefined, "Chromium"],
    [
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.4 Safari/605.1.15",
      undefined,
      "Safari",
    ],
    [
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Safari/605.1.15",
      undefined,
      "Safari",
    ],
  ])("names %s", (userAgent, brands, name) => {
    const userAgentData = brands === undefined ? undefined : { brands: brands.map((brand) => ({ brand })) };
    expect(browserName({ userAgent, ...(userAgentData ? { userAgentData } : {}) })).toBe(name);
  });
});
