import type { PaymentRole } from "./paymentClassifier";

// Match one normalized source at a time. In particular, a name of "card"
// and an unrelated placeholder of "number" must never form "card-number".
export const paymentTerms: Record<PaymentRole, RegExp[]> = {
  number: [
    /\b(?:(?:credit|debit|payment)-?)?(?:card|cc)-?(?:num(?:ber)?|no|pan)(?:-?[1-4])?\b/,
    /^(?:(?:credit|debit|payment)-?)?(?:card|cc)-?#[:*]?$/,
    /^no\.?-kartu-(?:kredit|debit)[:*]?$/,
    /numero-(?:(?:de|da|du|di|de-la|della)-)?(?:carte|tarjeta|cartao|carta)|numero-do-cartao/,
    /kartennummer|номер-(?:(?:кредитнои|банковскои|дебетовои)-)?карт(?:ки|[иы])|numer-karty|カード番号|卡[号號]|\bnomor-kartu\b/,
    /(?:^|[^\p{L}\p{N}])(?:رقم-البطاقة|מספר-כרטיס|카드-?번호|kart-numaras[ıi]|kaartnummer|cislo-karty|numarul-cardului|कार्ड-नंबर)(?![\p{L}\p{N}])/u,
  ],
  brand: [/(?:card|cc)-?(?:type|brand|network)/],
  given: [/(?:card-?holder|cc|card)-?(?:first|given)-?name|\b(?:first|given)-?name-on-card\b/],
  family: [/(?:card-?holder|cc|card)-?(?:last|family)-?name|\b(?:last|family)-?name-on-card\b/],
  code: [
    /\bc[.-]?(?:v[.-]?[vc](?:[.-]?2)?|s[.-]?c)\b|(?:cc|card)-?(?:cvv|cvc|csc|security-?code)/,
    /\b(?:cc|card)[.-]?(?:sec-?code|(?:security|verification)-?(?:value|number|code))\b/,
  ],
  name: [
    /^(?:(?:credit|debit)-?)?(?:card|cc)-?owner(?:-name)?[:*]?$|\bname-on-(?:the|your)-(?:credit-)?card\b/,
    /card-?holder|name-?on-?card|(?:card|\bcc)-?(?:full-?)?name/,
    /\bname-(?:as-)?(?:it-appears|printed|shown|embossed)-on-(?:(?:the|your)-)?(?:credit-)?card\b/,
    /karteninhaber|titulaire|titular-(?:de-la-)?tarjeta|ім.я-власника|名義人/,
    /detenteur-de-la-carte|nome-(?:del-)?titolare-(?:della-)?carta|nome-(?:impresso-no|do)-cartao|nombre-(?:en-la|de)-tarjeta/,
    /владельца-карты|владелец-карты|持卡人姓名|nama-(?:di|pemegang)-kartu/,
  ],
  month: [
    /(?:exp(?:ir[ey]|iration)?|card|\bcc)-?(?:month|mm)/,
    /mes-de-(?:caducidad|vencimiento)|mois-d['’]expiration|gultig-bis-\(?monat\b/,
  ],
  year: [
    /(?:exp(?:ir[ey]|iration)?|card|\bcc)-?(?:year|yy)/,
    /ano-de-(?:caducidad|vencimiento)|annee-d['’]expiration|gultig-bis-\(?jahr\b/,
  ],
  expiry: [
    /card-?exp|\bcc-?exp|expir(?:y|ation)/,
    /mm[-/.]*(?:yy|aa|jj|rr)|мм[-/.]*(?:рр|гг)/,
    /fecha-de-(?:caducidad|vencimiento)|gultig-bis|термін-діі|有効期限/,
  ],
};

// These words have common non-payment meanings. Require a card number
// in the same section before they can contribute to a decision.
export const contextualTerms = {
  code: /^(?:ccv-number|(?:credit-)?card-verification-?#)[:*]?$|security-?code|cod(?:igo|e)-(?:de-)?se(?:gu|cu)ri|prufnummer|код-безпеки|cryptogramme|guvenlik-kodu/,
  month: /^(?:month|mm)$/,
  year: /^(?:year|yy|yyyy)$/,
  expiry: /\b(?:aa[-/.]*yy(?:yy)?|ll[-/.]*aa(?:aa)?)\b|^(?:exp(?:ire)?\.?-?date|valid-(?:thru|through))[:*]?$/,
};

export const genericNumber = /^(?:number|numero|pan|(?:credit|debit)-?card)$/;

// These hints still need both a number and an expiration date in the same
// group. Ambiguous labels such as CID additionally need a short input.
const shortCode =
  /^(?:cid|ccv|cvn|cvd|security-(?:number|value)|verification-value|(?:credit-)?card-(?:identification-(?:number|code)|verification))[:*]?$/;
const localizedCode =
  /^(?:codigo-de-seguranca(?:-do-cartao)?|codice-di-sicurezza|sicherheitscode|セキュリティコード)[:*]?$/;
const cardCode =
  /^(?:payment-)?(?:(?:credit|debit)-?)?(?:cc|card)-(?:code|(?:verification|validation)-(?:value|number|num|no\.?|code))[:*]?$/;

export function codeHint(text: string, identifier: boolean): "short" | "qualified" | undefined {
  if (shortCode.test(text)) return "short";
  if (localizedCode.test(text) || /\b(?:cc|card)(?:-form|-details)?(?:[.-]cid|\[cid\])$/.test(text)) return "qualified";
  // Treat card[verification_value] and card.verificationValue alike.
  const path = text.replace(/\]?\[|\.(?=\w)/g, "-").replace(/\]$/, "");
  if (cardCode.test(path)) return "qualified";
  if (identifier) {
    // A payment namespace or array index can qualify a short label, but
    // cannot supply the label itself. Keep unknown prefixes such as account.
    const field = path
      .replace(/^payment-/, "")
      .replace(/^(?:(?:credit|debit)-?)?(?:card|cc)-/, "")
      .replace(/-\d+$/, "");
    if (shortCode.test(field)) return "short";
  }
}

export const unrelatedTerms = [
  /gift|loyalty|membership|member-?card|coupon|voucher|postal|birth|\bdob\b|one-?time|sms|otp|passcode/,
  /\b(?:library|insurance|identity|rewards?|student|id)-?card\b/,
  /cadeau|regalo|geschenk|cartao-presente|fidelidade|подарунк|подарочн|лояльности/,
  /会员|會員|礼品|禮品|礼物|禮物|kartu-(?:hadiah|identitas|anggota|keluarga|pelajar|pasien)|buono-regalo|carta-fedelta/,
  /هدايا|هدية|מתנה|기프트|hediye|darkov|cadou|गिफ्ट/,
];

export const unrelatedDate =
  /start|valid-from|issue(?!r)|delivery|shipping|geburt|liefer|naissance|nacimiento|nascimento|出生|生年月日|дата-рождения/;

// Exact date captions can describe one field or a pair. Keep the vocabulary
// index as evidence so a pair can be compared without retaining page text.
const expiryCaptions = [
  "expiry",
  "expiry-date",
  "expiration",
  "expiration-date",
  "valid-until",
  "gultig-bis",
  "date-d'expiration",
  "fecha-de-expiracion",
  "fecha-de-caducidad",
  "fecha-de-vencimiento",
  "data-di-scadenza",
  "scadenza",
  "data-de-validade",
  "validade",
  "срок-деиствия",
  "срок-деиствия-карты",
  "有効期限",
  "masa-berlaku",
];

export function expiryCaption(text: string): number | undefined {
  const index = expiryCaptions.indexOf(text.replaceAll("’", "'").replace(/[-:*：]+$/, ""));
  return index < 0 ? undefined : index;
}

export const monthPart = /^(?:month|mm|мм|monat|mes|mese|mois|месяц|月)$/;
export const yearPart = /^(?:year|yy(?:yy)?|aa(?:aa)?|jj(?:jj)?|гг(?:гг)?|jahr|ano|anno|annee|год|年)$/;
