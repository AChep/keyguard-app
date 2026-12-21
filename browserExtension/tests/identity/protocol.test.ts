import { describe, expect, it } from "vitest";
import { identityRoles } from "../../src/lib/protocol/identityFields";
import { InvalidResponse, parseResponse, type IdentityPage } from "../../src/lib/protocol/messages";

const page: IdentityPage = { origin: "https://shop.example", fields: ["email", "postal-code"], mode: "billing" };
const request = { ...page, handle: "handle" };
const item = { handle: "handle", title: "Home", available: ["email"] };

describe("identity protocol", () => {
  it("keeps only suggestion metadata and limits optional labels to the popup", () => {
    const details = { account: "Personal", folder: "Family" };
    const response = {
      id: 1,
      ok: true,
      items: [{ ...item, details: { ...details, phone: "secret" }, email: "secret" }],
      truncated: false,
    };
    expect(parseResponse("suggest_identities", response, { ...page, offset: 0 }).items).toEqual([item]);
    expect(parseResponse("suggest_identities", response, { ...page, offset: 0, include_details: true }).items).toEqual([
      { ...item, details },
    ]);
  });
  it.each([[], ["name"], ["email", "email"], ["ssn"], ["__proto__"]].map((available) => ({ available })))(
    "rejects invalid available fields $available",
    ({ available }) => {
      expect(() =>
        parseResponse(
          "suggest_identities",
          { items: [{ ...item, available }], truncated: false },
          { ...page, offset: 0 },
        ),
      ).toThrow(InvalidResponse);
    },
  );
  it.each(
    [
      {},
      { ssn: "private" },
      { name: "unrequested" },
      { email: " " },
      { email: 123 },
      { email: "ok", passportNumber: "private" },
      { constructor: "ignored" },
    ].map((values) => ({ values })),
  )("rejects malformed or expanded releases %j", ({ values }) => {
    expect(() => parseResponse("fill_identity", { values }, request)).toThrow(InvalidResponse);
  });
  it("accepts partial answers and all declared field roles", () => {
    const values = { "postal-code": "00123" };
    expect(parseResponse("fill_identity", { values }, request).values).toEqual(values);
    const all = Object.fromEntries(identityRoles.map((role) => [role, "test"]));
    expect(parseResponse("fill_identity", { values: all }, { ...request, fields: [...identityRoles] }).values).toEqual(
      all,
    );
  });
});
