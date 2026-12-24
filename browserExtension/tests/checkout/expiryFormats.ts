import { code, local, number, type Checkout } from "./cases.ts";

// The expected strings are examples, independent of the formatter. Check both
// standard autocomplete and sites that only supply an identifier and a mask.
const masks = [
  ["MM/YY", "03/31", "11/36"],
  ["mm / yyyy", "03/2031", "11/2036"],
  ["MM-YY", "03-31", "11-36"],
  ["MM - YYYY", "03-2031", "11-2036"],
  ["MM.YY", "03.31", "11.36"],
  ["MM.YYYY", "03.2031", "11.2036"],
  ["MMYY", "0331", "1136"],
  ["MMYYYY", "032031", "112036"],
  ["YY/MM", "31/03", "36/11"],
  ["YYYY / MM", "2031/03", "2036/11"],
  ["YY-MM", "31-03", "36-11"],
  ["yyyy-mm", "2031-03", "2036-11"],
  ["YY.MM", "31.03", "36.11"],
  ["YYYY.MM", "2031.03", "2036.11"],
  ["YYMM", "3103", "3611"],
  ["YYYYMM", "203103", "203611"],
  ["MM / AAAA", "03/2031", "11/2036"],
  ["MM.JJ", "03.31", "11.36"],
  ["MM-RRRR", "03-2031", "11-2036"],
  ["ММ.РРРР", "03.2031", "11.2036"],
  ["ММ/ГГ", "03/31", "11/36"],
  ["AA / YYYY", "03/2031", "11/2036"],
  ["LL-AA", "03-31", "11-36"],
] as const;

const masked = masks.flatMap(([hint, padded, short]) => {
  const id = hint.replaceAll(" ", "").replace("/", "-slash-");
  return [
    local(
      "expiry-mask/explicit/" + id,
      `<form>${number}<input autocomplete="cc-exp" placeholder="${hint}" maxlength="${padded.length}">${code}</form>`,
      ["number", ["expiry", padded], "code"],
    ),
    local(
      "expiry-mask/inferred/" + id,
      `<input name="cardNumber"><input type="tel" name="expiryDate" placeholder="${hint}"><input name="cvc">`,
      ["number", ["expiry", short], "code"],
      { card: { month: "11", year: "36" } },
    ),
  ];
});

const noMask = [
  ["compact-short", 'maxlength="4"', "0935"],
  ["short", 'maxlength="5"', "09/35"],
  ["compact-long", 'maxlength="6"', "092035"],
  ["long", 'maxlength="7"', "09/2035"],
  ["native", 'type="month"', "2035-09"],
] as const;

// A stored month may be a single digit. Matching by value alone would
// select the following month in a zero-based list.
const months = [
  ["1", '<option value="0">January</option><option value="1">February</option>', "0"],
  ["02", '<option value="01">Feb.</option><option value="02">Mar.</option>', "01"],
  ["3", '<option value="mar">Mars</option><option value="apr">Avril</option>', "mar"],
  ["04", '<option value="object:5">04 - April</option><option value="object:6">05 - May</option>', "object:5"],
  ["5", '<option value="a">MAY</option><option value="b">JUN</option>', "a"],
  ["06", '<option value="5">6-Jun</option><option value="6">7-Jul</option>', "5"],
  ["7", '<option value="07">Juillet</option><option value="08">Août</option>', "07"],
  ["08", '<option value="august">Agosto</option><option value="september">Septiembre</option>', "august"],
  ["9", '<option disabled value="old">Sep</option><option value="valid">September</option>', "valid"],
  ["10", '<option value="10">10月</option><option value="11">11月</option>', "10"],
  ["11", '<option value="m10">October</option><option value="m11">Nov 11</option>', "m11"],
  ["12", '<option value="11">11</option><option value="12">12</option>', "12"],
] as const;
const years = [
  ["short", '<option value="30">2030</option><option value="31">2031</option>', "31"],
  ["label", '<option value="y-1">31</option><option value="y-2">32</option>', "y-1"],
  ["value", '<option value="2031">2031年</option><option value="2032">2032年</option>', "2031"],
  ["disabled", '<option disabled value="old">2031</option><option value="new">2031</option>', "new"],
] as const;

const selections = months.flatMap(([month, options, value]) =>
  years.map(([id, choices, year]) =>
    local(
      `expiry-select/${id}/${month}`,
      `<form>${number}<select autocomplete="cc-exp-month"><option value="">MM</option>${options}</select>
       <select autocomplete="cc-exp-year"><option disabled selected>YYYY</option>${choices}</select>${code}</form>`,
      ["number", ["month", value], ["year", year], "code"],
      { card: { month } },
    ),
  ),
);

const start = new Date().getFullYear();
const future = [start, start + 1, start + 2, start + 3].map((year) => `<option>${year}</option>`).join("");
const yearList = `<option value="">Year</option>${future}`;
const markedYear = `<select autocomplete="cc-exp-year">${yearList}</select>`;
const calendar = { card: { year: String(start + 2) } };

function options(label: (n: number) => string) {
  return '<option value="">Month</option>' + Array.from({ length: 12 }, (_, i) => label(i + 1)).join("");
}

const monthLists = [
  ["numeric", options((n) => `<option>${n}</option>`), "3"],
  ["padded", options((n) => `<option>${String(n).padStart(2, "0")}</option>`), "03"],
  ["indexed", options((n) => `<option value="${n - 1}">${n}月</option>`), "2"],
  ["opaque", options((n) => `<option value="m:${n}">${n} - Month</option>`), "m:3"],
  ["localized", options((n) => `<option value="${n}">${n}月</option>`), "3"],
] as const;

// A list of twelve choices could be a card month or an unrelated date.
// A lone sequence needs a neighboring, independently identified date select.
const sequences = monthLists.flatMap(([id, list, value]) => {
  const month = `<select>${list}</select>`;
  const pair = `<select>${yearList}</select>`;
  return [
    local(`expiry-sequence/pair/${id}`, number + pair + month, ["number", "year", ["month", value]], calendar),
    local(
      `expiry-sequence/neighbor/${id}`,
      number + month + markedYear,
      ["number", ["month", value], "year"],
      calendar,
    ),
    local(
      `expiry-sequence/checkbox/${id}`,
      number + markedYear + '<input type="checkbox">' + month,
      ["number", "year", null, ["month", value]],
      calendar,
    ),
    local(
      `expiry-sequence/contact/${id}`,
      number + month + '<input autocomplete="email">' + markedYear,
      ["number", null, null, "year"],
      calendar,
    ),
    local(
      `expiry-sequence/competing/${id}`,
      number + month + markedYear + month,
      ["number", null, "year", null],
      calendar,
    ),
    local(
      `expiry-sequence/birthday/${id}`,
      number + `<select autocomplete="bday-month">${list}</select>` + markedYear,
      ["number", null, "year"],
      calendar,
    ),
  ];
});

export const expiryFormats: Checkout[] = [
  ...masked,
  ...noMask.map(([id, attributes, expected]) =>
    local(
      "expiry-mask/fallback/" + id,
      `<label>Card number<input></label><input autocomplete="cc-exp" ${attributes}>`,
      ["number", ["expiry", expected]],
      { card: { month: "9", year: "35" } },
    ),
  ),
  ...selections,
  ...sequences,
];
