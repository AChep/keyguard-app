import type { AddressMode, IdentityRole } from "../protocol/identityFields";
import { folded, identifier } from "./fieldHints";

const terms: [IdentityRole, RegExp][] = [
  ["given-name", /^(first-?name|given-?name|fname|vorname|voornaam|prenom|nombres?|nome|forename-?s?)$/],
  ["additional-name", /^(middle-?name|additional-?name|mname|zweiter-vorname)$/],
  [
    "family-name",
    /^(last-?name|family-?name|surname|lname|nachname|achternaam|nom-de-famille|apellido-?s?|cognome|sobrenome)$/,
  ],
  [
    "name",
    /^(full-?name|first-(and-|name-)?last-name|name-first-and-last|name-(and-)?surname|vollstandiger-name|vor-und-nachname|what(-s|-is)-your-full-name|tu-nombre-completo|your-full-name|nombre-y-apellidos?|nom-complet|nombre-completo|nome-completo)$/,
  ],
  ["honorific-prefix", /^(salutation|honorific-prefix|anrede|civilite)$/],
  [
    "organization",
    /^(company(-?name)?|org|business-name|bedrijf(snaam)?|unternehmen|azienda|compania|organi[sz]ation(-?name)?|firma|firmenname|societe|empresa|sociedad|ragione-sociale)$/,
  ],
  ["email", /^(e-?mail(-?(address|adresse|adres))?|indirizzo-email|courriel|correo-electronico|adresse-e-?mail)$/],
  [
    "tel",
    /^((mobile|home|cell|contact|daytime)-?)?(phone(-?number)?|phone-no|mobile-no|cell|telephone-mobile|work-phone|day-phone|contact-number-for-call-back|phone-with-area-code|telephone-fixe|contact-phone-number|mobiele-nummer|mobiltelefon|rufnummer|ihre-rufnummer|numero-di-telefono(-cellulare)?|telefoon(nummer)?|tel|telephone|telefon(nummer)?|telefono|telefone|mobile)$/,
  ],
  [
    "address-line1",
    /^((street-?)?address(-?line)?-?1|address|street(-?address)?|addr-?1|stra(ß|ss)e-und-hausnummer|adresse|direccion|endereco|indirizzo|street-?1|adres-?1?|straat-en-huisnummer|straat-huisnummer|house-number-and-street)$/,
  ],
  [
    "address-line2",
    /^((street-?)?address(-?line)?-?2|addr-?2|street2|adres-?2|adresszusatz|complement-d-adresse|complemento|indirizzo-2)$/,
  ],
  ["address-line3", /^((street-?)?address(-?line)?-?3|addr-?3)$/],
  [
    "address-level2",
    /^(city(-?name)?|town|town-city|city-town|locality|plaats|woonplaats|stad|gemeente|localita|comune|stadt|ort|ville|ciudad|poblacion|cidade|citta)$/,
  ],
  [
    "address-level1",
    /^(state(-or)?(-?province)?(-region)?(-county)?|province(-?state)?|region(-provincia)?|bundesland|provincia|provincie|staat-provincie-regio|estado|county-state-region)$/,
  ],
  [
    "postal-code",
    /^(zip(-post(al)?)?(-?code)?|post(al)?-?code(-zip)?|plz|postleitzahl|code-postal|codigo-postal|cep|cap(-codice-postale)?|codice-di-avviamento-postale)$/,
  ],
  ["country-name", /^(country(-?(name|id|region))?|land|pays|pais(-o-region|-regiao)?|paese|nazione)$/],
];

// Exact labels in scripts that don't use the Latin alphabet. Normalize the
// vocabulary with the same rules as the input (including combining marks).
const localized = new Map<string, IdentityRole>();
function labels(role: IdentityRole, ...texts: string[]) {
  for (const text of texts) localized.set(words(text), role);
}
labels("given-name", "名", "名字", "Ім’я", "Имя");
labels("family-name", "姓", "姓氏", "Прізвище", "Фамилия");
labels("name", "氏名", "お名前", "성명", "姓名", "ПІБ");
labels("organization", "회사", "会社名", "会社", "公司", "Компанія", "Назва компанії", "Название компании");
labels("address-line1", "住所1", "住所", "地址", "住家地址", "Адреса", "Адрес");
labels("address-line2", "住所2", "地址2");
labels("address-level2", "市区町村", "市町村", "市", "Місто", "Город");
labels("address-level1", "都道府県", "省", "Область");
labels("postal-code", "郵便番号", "우편번호", "邮编", "郵遞區號", "Поштовий індекс", "Почтовый индекс");
labels("country-name", "国", "国家", "Країна", "Страна");
labels("email", "メールアドレス", "邮箱", "電郵地址", "Електронна пошта", "Электронная почта");
labels("tel", "電話番号", "전화번호", "电话", "電話", "Телефон", "Номер телефону");

const protectedTerm =
  /(^|-)(user(-?name|-?id)?|login|pass(word|code|port)?|otp|one-time|webauthn|card(holder)?|cartao|tarjeta|karte|kreditkarte|karteninhaber|cc|cvv(field)?|cvc(field)?|security|verification|code-verification|promo|coupon|gift|price|amount|iban|bank|wallet|crypto|bitcoin|tax|ssn|licen[sc]e|account|search|recipient|newsletter|confirm(ation)?|re-?type|re-?enter|alternate|secondary|child|student|friend|guardian|beneficiary|emergency|maiden|spouse|parent|nationality|birth|dial(-?code)?|calling-code|country-prefix|country-code-phone|phone-country|tel-country|middle-initial|find-a-store|locator|extension|ext|fax|street-name|straßenname|strassenname|hausnr|house-number(?!-and-street)|repetir|confirma|herhaal|bestatigen|wiederholen|repeat|billing-code|initial|(phone|tel)-?[0-9]+|area-code|phonetic|kana|nickname|display-name|pet)(-|$)/;

export function protectedDetail(key: string): boolean {
  if (protectedTerm.test(key)) return true;
  if (/(^|-)(huisnummer|hausnummer)(-|$)/.test(key))
    return !/^(straat(-en)?-huisnummer|stra(ß|ss)e-und-hausnummer)$/.test(key);
  return /^(plz-ort|zip-city|city-state-zip|postcode-city|postal-code-and-city)$/.test(key);
}

export function identityTerm(key: string): IdentityRole | undefined {
  return localized.get(key) ?? terms.find(([, pattern]) => pattern.test(key))?.[0];
}

export function words(text: string): string {
  return folded(identifier(text))
    .replace(/[^\p{L}\d]+/gu, "-")
    .replace(/^-|-$/g, "");
}

/** null means conflicting evidence, undefined means no mode was given. */
export function addressMode(text: string): AddressMode | null | undefined {
  const value = words(text);
  const shipping =
    /(^|-)(shipping|ship|shipto|delivery|lieferadresse|lieferanschrift|envio|entrega|verzendadres|spedizione)(-|$)/.test(
      value,
    );
  const billing =
    /(^|-)(billing|bill|billto|rechnungsadresse|rechnungsanschrift|facturacion|faturamento|factuuradres|fatturazione)(-|$)/.test(
      value,
    );
  if (shipping && billing) return null;
  return shipping ? "shipping" : billing ? "billing" : undefined;
}
