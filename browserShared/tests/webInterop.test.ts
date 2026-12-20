import { expect, vi } from "vitest";
import { WebReceiver, type Received } from "../src/sharing/receive";
import { loadNoise } from "../src/crypto/wasm";
import { interopTest, pairWithDriver } from "./support/interop";

interopTest("receives just the selected username and a multi-window file", async () => {
  let item: Received | undefined;
  const session = new WebReceiver(
    await loadNoise(),
    () => {},
    (result) => {
      item = result;
    },
  );
  await pairWithDriver(session);
  await vi.waitFor(() => expect(item).toBeDefined(), { timeout: 10000 });
  expect(item!.fields).toEqual([{ label: expect.any(String), value: "alice" }]);
  expect(item!.files).toHaveLength(1);
  expect(item!.files[0]!.name).toBe("file.bin");
  expect(item!.files[0]!.data).toEqual(Uint8Array.from({ length: 72023 }, (_, i) => i));
  expect(session.status.stage).toBe("ended");
});
