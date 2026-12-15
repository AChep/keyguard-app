// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AutoMenuController } from "../src/lib/content/autoMenu";
import type { ContentRequest } from "../src/lib/page/messages";

beforeEach(() => vi.useFakeTimers());
afterEach(() => {
  document.body.replaceChildren();
  vi.useRealTimers();
});

function setup() {
  const field = document.createElement("input");
  document.body.append(field);
  field.focus();
  const reply = Promise.withResolvers<boolean>();
  const send = vi.fn((request: ContentRequest) =>
    request.kind === "menu_prepare" ? reply.promise : Promise.resolve(false),
  );
  const open = vi.fn();
  const eligible = vi.fn(() => ({ role: "username" as const, webauthn: false, form: null }));
  const auto = new AutoMenuController(send, eligible, open);
  return { auto, field, send, open, reply, eligible };
}

describe("automatic inline menu focus", () => {
  it("waits for focus to settle and passes a useful result to exactly one open", async () => {
    const { field, auto, send, open, reply } = setup();
    auto.focus(field);
    await vi.advanceTimersByTimeAsync(149);
    expect(send).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(send).toHaveBeenCalledExactlyOnceWith({
      kind: "menu_prepare",
      id: expect.any(String),
      role: "username",
      webauthn: false,
      url: document.URL,
    });
    expect(open).not.toHaveBeenCalled();
    reply.resolve(true);
    await vi.advanceTimersByTimeAsync(1000);
    expect(open).toHaveBeenCalledExactlyOnceWith(field, expect.any(String), {
      role: "username",
      webauthn: false,
      form: null,
    });
  });

  it("leaves populated fields, read-only inputs and expanded comboboxes alone", async () => {
    const { field, auto, send } = setup();
    field.value = "example";
    auto.focus(field);
    await vi.advanceTimersByTimeAsync(200);
    field.value = "";
    field.readOnly = true;
    auto.focus(field);
    await vi.advanceTimersByTimeAsync(200);
    field.readOnly = false;
    field.setAttribute("role", "combobox");
    field.setAttribute("aria-expanded", "true");
    auto.focus(field);
    await vi.advanceTimersByTimeAsync(200);
    expect(send).not.toHaveBeenCalled();
  });

  it.each(["blur", "input", "combobox", "replacement", "cancel", "changed value"])(
    "discards late results after %s",
    async (reason) => {
      const { field, auto, send, open, reply } = setup();
      field.setAttribute("role", "combobox");
      auto.focus(field);
      await vi.advanceTimersByTimeAsync(150);
      if (reason === "combobox") field.setAttribute("aria-expanded", "true");
      else if (reason === "replacement") auto.focus(document.createElement("input"));
      else if (reason === "cancel") auto.cancel();
      else if (reason === "changed value") field.value = "filled";
      else field.dispatchEvent(new Event(reason));
      reply.resolve(true);
      await vi.advanceTimersByTimeAsync(1);
      expect(send).toHaveBeenLastCalledWith({ kind: "menu_cancel", id: expect.any(String) });
      expect(open).not.toHaveBeenCalled();
      auto.cancel();
    },
  );

  it("allows an explicit open to reuse the pending lookup without automatic reopening", async () => {
    const { field, auto, send, open, reply } = setup();
    auto.focus(field);
    await vi.advanceTimersByTimeAsync(150);
    expect(send.mock.calls[0]![0]).toMatchObject({ id: auto.take(field) });
    reply.resolve(true);
    await vi.advanceTimersByTimeAsync(500);
    expect(send).toHaveBeenCalledTimes(1);
    expect(open).not.toHaveBeenCalled();
  });
});
