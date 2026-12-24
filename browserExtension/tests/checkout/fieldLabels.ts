import { code, local, number, type Checkout, type Expected } from "./cases.ts";

const captions: [id: string, prefix: string, suffix: string, expected: Expected][] = [
  ["number", "Card", "number", "number"],
  ["name", "Name", "on card", "name"],
  ["given", "First name", "on card", ["name", "Ada"]],
  ["family", "Last name", "on card", ["name", "Lovelace"]],
  ["brand", "Card", "type", "brand"],
  ["code", "Card", "security code", "code"],
  ["month", "Expiration", "month", "month"],
  ["year", "Expiration", "year", "year"],
];

// A caption can follow a control or span multiple elements. A help message
// or a link alone should never identify a payment field.
export const fieldLabels: Checkout[] = captions.flatMap(([id, prefix, suffix, role]) => {
  const text = `${prefix} ${suffix}`;
  const companion = role === "number" ? code : number;
  const other = role === "number" ? "code" : "number";
  function example(scenario: string, html: string, target: Expected) {
    const refuse = target === null && role === "number";
    return local(
      `caption/${scenario}/${id}`,
      `<form>${companion}<div>${html}</div></form>`,
      [refuse ? null : other, target],
      refuse ? { refuse: "negative" } : {},
    );
  }
  return [
    example("after", `<input id="f1"><label for="f1">${text}</label>`, role),
    example("wrapped", `<label><b>${prefix}</b> <span>${suffix}</span><input></label>`, role),
    example(
      "references",
      `<span id="suffix">${suffix}</span><input aria-labelledby="prefix optional suffix"><span id="prefix">${prefix}</span>`,
      role,
    ),
    example("nearby", `<span>${text}</span><span><input></span>`, role),
    example("help", `<input aria-describedby="help"><small id="help">${text}</small>`, null),
    example("link", `<a href="#details">${text}</a><input>`, null),
  ];
});
