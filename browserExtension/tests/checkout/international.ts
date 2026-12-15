import { code, local, negative, number, type Checkout } from "./cases.ts";
import { embed, frame, hosted } from "./hosted.ts";

const hostedNumber = frame("payment", number, ["number"]);
const localizedDate = frame(
  "validity",
  "<label>Gültig bis (Monat)<input></label>",
  ["month"],
  "https://date.provider.test",
);

export const internationalCases: Checkout[] = [
  local(
    "international/de",
    '<form><input placeholder="Kreditkartennummer"><input aria-label="Gültig bis (Jahr)"><input aria-label="Gültig bis (Monat)"><input placeholder="Prüfnummer"></form>',
    ["number", "year", "month", "code"],
  ),
  local(
    "international/it",
    '<form><input aria-label="Numero della carta"><input placeholder="Nome del titolare della carta"><label>Scadenza<input inputmode="numeric"></label> / <label>Scadenza<input inputmode="numeric"></label><input placeholder="CVC"></form>',
    ["number", "name", "month", "year", "code"],
  ),
  local(
    "international/es",
    '<form><label>Titular de la tarjeta<input></label><input aria-label="Número de tarjeta"><input aria-label="Fecha de vencimiento" placeholder="AA"><input aria-label="Fecha de vencimiento" placeholder="MM"></form>',
    ["name", "number", ["year", "31"], "month"],
  ),
  local(
    "international/pt",
    '<form><input aria-label="Nome impresso no cartão"><input aria-label="Número do cartão"><label>Validade<input maxlength="4"></label><label>Validade<input maxlength="2"></label></form>',
    ["name", "number", "year", "month"],
  ),
  local(
    "international/ru",
    '<form><input aria-label="Номер банковской карты"><label>Владелец карты<input></label><label>Срок действия<input placeholder="ММ"></label><label>Срок действия<input placeholder="ГГ"></label></form>',
    ["number", "name", "month", ["year", "31"]],
  ),
  local(
    "international/zh",
    '<form><input placeholder="信用卡卡號"><input placeholder="持卡人姓名"><label>年<input maxlength="2"></label><label>月<input maxlength="2"></label></form>',
    ["number", "name", ["year", "31"], "month"],
  ),
  local(
    "international/ja",
    '<form><input placeholder="カード番号"><label>カード名義人<input></label><label>有効期限<input placeholder="MM"></label><label>有効期限<input placeholder="YY"></label></form>',
    ["number", "name", "month", ["year", "31"]],
  ),
  local(
    "international/id",
    '<form><input aria-label="Nomor kartu kredit"><input aria-label="Nama pemegang kartu"><label>Masa berlaku<input placeholder="MM/YY"></label></form>',
    ["number", "name", "expiry"],
  ),
  local(
    "international/fr",
    '<form><input aria-label="Numéro de la carte"><input placeholder="Détenteur de la carte"><label>Date d’expiration<input name="year"></label><label>Date d’expiration<input name="month"></label></form>',
    ["number", "name", "year", "month"],
  ),
  local(
    "international/adjacent",
    '<form><input aria-label="Card number"><input aria-label="Expiry date"><input aria-label="Expiry date"><input placeholder="CVV"></form>',
    ["number", "month", "year", "code"],
  ),
  local(
    "international/unrelated",
    `<form>${number}${code}<label>Geburtsmonat<input></label><label>Geburtsjahr<input></label><label>Liefertermin<input placeholder="MM"></label></form>`,
    ["number", "code", null, null, null],
  ),
  negative("international-gift", '<label>Nomor kartu hadiah<input></label><input placeholder="MM/YY">', 2),
  negative("international-member", '<label>会员卡号<input></label><input placeholder="MM/YY">', 2),
  negative("international-id", '<input aria-label="Nomor kartu identitas"><input aria-label="Masa berlaku">', 2),
  local(
    "policy/duplicate-combined",
    `<form>${number}${code}<label>Expiry date<input placeholder="MM/YY"></label><label>Expiry date<input placeholder="MM/YY"></label></form>`,
    [null, null, null, null],
    { refuse: "policy" },
  ),
  hosted(
    "policy/localized-expiry",
    embed(hostedNumber) + embed(localizedDate),
    [],
    [hostedNumber, localizedDate],
    true,
  ),
];
