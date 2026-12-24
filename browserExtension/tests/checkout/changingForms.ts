import { code, expiry, local, name, number, standard, type Checkout, type Expected } from "./cases.ts";
import { scripted } from "./expansion.ts";

// Change the original control without changing the number of inputs. Each
// case must reach the fill, refuse the stale target and leave it untouched.
const changes = [
  ["disabled", "this.disabled=true"],
  ["collapsed", "this.hidden=true"],
  ["opt-out", "this.setAttribute('data-keyguard-ignore','')"],
  ["owner", "this.setAttribute('form','delivery')"],
  ["replacement", "this.replaceWith(this.cloneNode())"],
  ["role", "this.autocomplete='postal-code'"],
] as const;

const stale = changes.flatMap(([id, change]) =>
  (["focus", "microtask", "keydown", "keypress"] as const).map((event) => {
    const handler = event === "microtask" ? `onfocus="queueMicrotask(()=>{${change}})"` : `on${event}="${change}"`;
    return local(
      `changing/${event}/${id}`,
      `<form><input autocomplete="cc-number" ${handler}></form><form id="delivery"></form>`,
      [null],
      { browserOnly: true, stale: true },
    );
  }),
);

// The selected checkout can be identified by any of its card controls,
// whether the two choices are separate forms or sections in the same form.
const tokens = ["name", "number", "type", "exp-month", "exp-year", "csc"];
const active: Expected[] = ["name", "number", "brand", "month", "year", "code"];
const inactive = active.map(() => null);
function section(prefix: string) {
  return tokens.map((token) => `<input autocomplete="${prefix}cc-${token}">`).join("");
}
const focused = tokens.flatMap((token) => [
  scripted(
    "choose/form/" + token,
    `<form>${section("")}</form><form>${section("")}</form>
     <script>document.forms[1].querySelector('[autocomplete="cc-${token}"]').focus()</script>`,
    [...inactive, ...active],
  ),
  scripted(
    "choose/section/" + token,
    `<form>${section("section-main ")}${section("section-other ")}</form>
     <script>document.querySelector('[autocomplete="section-main cc-${token}"]').focus()</script>`,
    [...active, ...inactive],
  ),
]);

// The new detail must stay empty until the next approval. The number mask
// proves that the page received the input event that reveals the detail.
const revealed = ["name", "type", "exp", "exp-month", "csc"].flatMap((token) =>
  ["hidden", "disabled"].map((attribute) =>
    scripted(
      `reveal/${attribute}/${token}`,
      `<form><input autocomplete="cc-number" oninput="document.getElementById('later').${attribute}=false;
        this.value=this.value.match(/.{1,4}/g).join(' ')">
       <input id="later" autocomplete="cc-${token}" ${attribute}>${token === "csc" ? expiry : code}</form>`,
      [["number", "4242 4242 4242 4242"], null, token === "csc" ? "expiry" : "code"],
    ),
  ),
);

const contents: [id: string, html: string, expected: Expected[]][] = [
  ["cardholder", name + standard, ["name", "number", "expiry", "code"]],
  [
    "section",
    '<input autocomplete="section-one cc-number"><input autocomplete="section-two cc-csc">',
    ["number", null],
  ],
  ["associated", '<label for="n">Card number</label><input id="n"><input placeholder="MM/YY">', ["number", "expiry"]],
  ["picker", number + '<input type="month" autocomplete="cc-exp">' + code, ["number", ["expiry", "2031-03"], "code"]],
  ["inferred", '<input aria-label="Card number"><input data-stripe="cvc">', ["number", "code"]],
];

const shadow = contents.flatMap(([id, html, expected]) => {
  const attach = `<script>
    document.querySelector("payment-widget").attachShadow({mode:"open"}).innerHTML=${JSON.stringify(`<form>${html}</form>`)}
  </script>`;
  return [
    scripted(
      "shadow/contact/" + id,
      `<form><input autocomplete="billing name"><input autocomplete="email"></form><payment-widget></payment-widget>${attach}`,
      [null, null, ...expected],
    ),
    scripted(
      "shadow/other-form/" + id,
      `<payment-widget></payment-widget><form><input autocomplete="cc-csc"><input autocomplete="cc-exp"></form>${attach}`,
      [...expected, null, null],
    ),
  ];
});

export const changingForms: Checkout[] = [...stale, ...focused, ...revealed, ...shadow];
