import { expect, vi } from "vitest";
import { PhoneSession } from "../src/sharing/fill";
import { loadNoise } from "../src/crypto/wasm";
import { interopTest, pairWithDriver } from "./support/interop";

interopTest("fills a synthetic login approved by the Kotlin owner", async () => {
  const session = new PhoneSession(
    await loadNoise(),
    () => {},
    () => {},
  );
  await pairWithDriver(session);
  await vi.waitFor(() => expect(session.status.stage).toBe("ready"), { timeout: 10000 });
  const result = await session.request(
    "https://login.example.com/sign-in?account=work#login",
    { username: true, password: true },
    new AbortController().signal,
  );
  expect(result).toEqual({ username: "alice", password: "secret-work" });
  session.delivered();
  if (process.env.KEYGUARD_TEST_TIMED === "true") {
    expect(session.status.stage).toBe("ready");
    const request = async (site: string) => {
      // The minimum interval between interactive prompts, on both peers.
      await new Promise((resolve) => setTimeout(resolve, 2100));
      return session.request(site, { username: false, password: true }, new AbortController().signal);
    };
    expect(await request("https://other.example/")).toEqual({ username: undefined, password: undefined });
    session.delivered();
    await expect(request("https://payroll.example/")).rejects.toThrow();
    expect(session.signal.aborted).toBe(true);
  } else {
    expect(session.status.stage).toBe("ended");
  }
});
