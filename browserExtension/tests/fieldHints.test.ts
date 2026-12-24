// The text forms that every field classifier matches its words against.
import { expect, it } from "vitest";
import { folded, identifier, normalized } from "../src/lib/content/fieldHints";

it("joins words with a dash", () => {
  expect(normalized("  Card  number_2 ")).toBe("Card-number-2");
  expect(normalized(null)).toBe("");
});

it("reads camelCase names and acronyms as words", () => {
  expect(identifier("sshKeyName")).toBe("ssh-Key-Name");
  expect(identifier("CVCCode")).toBe("CVC-Code");
  expect(identifier("gpg_key[armoredPublicKey]")).toBe("gpg-key[armored-Public-Key]");
});

it("folds case and accents", () => {
  expect(folded("Número de Tarjeta")).toBe("numero de tarjeta");
});
