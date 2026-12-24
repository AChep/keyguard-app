import { connect } from "node:net";
import { expect, it, onTestFinished, vi } from "vitest";
import type { ShareChannel } from "../../src/sharing/channel";

// Kotlin starts the driver and supplies the port of a running local relay.
export const interopTest = it.runIf(process.env.KEYGUARD_TEST_DRIVER_PORT);

function testPort(name: string) {
  const port = Number(process.env[name]);
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error(`Missing or invalid ${name}`);
  return port;
}

async function exchangeInvitation(invitation: string): Promise<string> {
  const control = connect(testPort("KEYGUARD_TEST_DRIVER_PORT"), "127.0.0.1");
  onTestFinished(() => {
    control.destroy();
  });
  control.write(invitation + "\n");
  let input = "";
  for await (const chunk of control.setEncoding("utf8")) {
    input += chunk;
    const end = input.indexOf("\n");
    if (end !== -1) return input.slice(0, end).trim();
  }
  throw new Error("Driver disconnected before sending the verification code");
}

export async function pairWithDriver(session: ShareChannel) {
  onTestFinished(() => session.end());
  const port = testPort("KEYGUARD_TEST_RELAY_PORT");
  await session.open(() => new WebSocket("ws://127.0.0.1:" + port + "/v1/ws"));
  await vi.waitFor(() => expect(session.status.stage).toBe("scan"), { timeout: 10_000 });
  const digits = await exchangeInvitation(session.status.invitation!);
  await vi.waitFor(() => expect(session.status.stage).toBe("code"), { timeout: 10_000 });
  session.confirm(digits);
}
