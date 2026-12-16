import { code, local, number, type Checkout } from "./cases.ts";

// Synthetic forms. Compare the same words in an accessible name, in nearby
// text and next to a nonpayment card. Do not add English identifiers to help
// the classifier distinguish the two kinds of card.
const labels = [
  ["en", "Debit card number", "Rewards card number", "MM/YY", "Security code"],
  ["de", "Kreditkartennummer", "Geschenkkartennummer", "MM/JJ", "Prüfnummer"],
  ["es", "Número de la tarjeta", "Número de la tarjeta regalo", "MM/AA", "Código de seguridad"],
  ["fr", "Numéro de carte", "Numéro de carte cadeau", "MM/AA", "Cryptogramme"],
  ["it", "Numero della carta", "Numero carta fedeltà", "MM/AA", "Codice di sicurezza"],
  ["pt", "Número do cartão", "Número do cartão presente", "MM/AA", "Código de segurança"],
  ["uk", "Номер картки", "Номер подарункової картки", "ММ/РР", "Код безпеки"],
  ["ru", "Номер банковской карты", "Номер карты лояльности", "ММ/ГГ", "CVC"],
  ["ja", "カード番号", "ギフトカード番号", "MM/YY", "セキュリティコード"],
  ["zh-Hans", "信用卡卡号", "会员卡号", "MM/YY", "CVV"],
  ["zh-Hant", "信用卡卡號", "禮品卡號", "MM/YY", "CVC"],
  ["id", "Nomor kartu kredit", "Nomor kartu anggota", "MM/YY", "CVV"],
  ["ar", "رقم البطاقة", "رقم بطاقة الهدايا", "MM/YY", "CVV"],
  ["he", "מספר כרטיס", "מספר כרטיס מתנה", "MM/YY", "CVV"],
  ["ko", "카드 번호", "기프트 카드 번호", "MM/YY", "CVC"],
  ["tr", "Kart numarası", "Hediye kart numarası", "AA/YY", "Güvenlik kodu"],
  ["nl", "Kaartnummer", "Cadeaukaartnummer", "MM/JJ", "CVC"],
  ["cs", "Číslo karty", "Číslo dárkové karty", "MM/RR", "CVV"],
  ["ro", "Numărul cardului", "Numărul cardului cadou", "LL/AA", "CVV"],
  ["hi", "कार्ड नंबर", "गिफ्ट कार्ड नंबर", "MM/YY", "CVV"],
] as const;

const translated = labels.flatMap(([lang, pan, other, mask, security]) => {
  const form = (body: string) => `<form lang="${lang}" dir="auto">${body}</form>`;
  const tail = `<input type="tel" placeholder="${mask}"><label>${security}<input maxlength="4"></label>`;
  const nonpayment = `<input aria-label="${other}" inputmode="numeric">`;
  return [
    local(
      "translated/labelledby/" + lang,
      form(`<span id="caption">${pan}</span><input aria-labelledby="caption required" type="tel">
        <span id="required">*</span>${tail}`),
      ["number", "expiry", "code"],
    ),
    local(
      "translated/nearby/" + lang,
      form(`<div><strong>${pan}</strong><span><input autocomplete="off" inputmode="numeric"></span></div>
        <input autocomplete="cc-exp-year" maxlength="2"><input autocomplete="cc-exp-month">
        <input placeholder="${security}" maxlength="3">`),
      ["number", ["year", "31"], "month", "code"],
    ),
    local(
      "translated/mixed/" + lang,
      form(`${nonpayment}<input type="password" placeholder="PIN"><label>${pan}<input></label>${tail}`),
      [null, null, "number", "expiry", "code"],
    ),
    local("translated/nonpayment/" + lang, form(nonpayment + tail), [null, null, null], { refuse: "negative" }),
  ];
});

// Two inputs can share one accessible caption. A pair of complete date
// masks, however, must not be silently interpreted as separate date parts.
const captions = [
  ["en", "Valid until", "Month", "Year"],
  ["de", "Gültig bis", "Monat", "Jahr"],
  ["es", "Fecha de caducidad", "Mes", "Año"],
  ["es-MX", "Fecha de vencimiento", "Mes", "Año"],
  ["fr", "Date d’expiration", "Mois", "Année"],
  ["it", "Data di scadenza", "Mese", "Anno"],
  ["pt", "Data de validade", "Mês", "Ano"],
  ["pt-BR", "Validade", "Mês", "Ano"],
  ["ru", "Срок действия карты", "Месяц", "Год"],
  ["ja", "有効期限", "月", "年"],
  ["id", "Masa berlaku", "MM", "YYYY"],
] as const;

const sharedDates = captions.flatMap(([lang, caption, month, year]) => {
  const title = `<span id="validity">${caption}</span>`;
  const field = '<input aria-labelledby="validity" inputmode="numeric"';
  const start = `<form lang="${lang}">${number}${title}`;
  return [
    local(
      "shared-date/parts/" + lang,
      `${start}${field} placeholder="${month}">${field} placeholder="${year}"></form>`,
      ["number", "month", "year"],
    ),
    local("shared-date/year-first/" + lang, `${start}${field} maxlength="4">${field} maxlength="2">${code}</form>`, [
      "number",
      "year",
      "month",
      "code",
    ]),
    local("shared-date/short/" + lang, `${start}${field} maxlength="2">${field} maxlength="2">${code}</form>`, [
      "number",
      "month",
      ["year", "31"],
      "code",
    ]),
    local(
      "shared-date/two-masks/" + lang,
      `${start}${field} placeholder="MM/YY">${field} placeholder="MM/YY">${code}</form>`,
      [null, null, null, null],
      { refuse: "policy" },
    ),
  ];
});

export const localizedLayouts: Checkout[] = [...translated, ...sharedDates];
