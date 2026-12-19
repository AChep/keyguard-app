import { readFileSync } from 'node:fs';
import { parse } from 'csv-parse/sync';

interface Concept {
  id: string;
  english: string;
  aliases: string;
  domain: string;
  definition: string;
  examples: string;
  part_of_speech: string;
  policy: 'localize' | 'preserve' | 'platform' | 'context';
}

interface Translation {
  id: string;
  preferred: string;
  variants: string;
  avoid_in_context: string;
  usage: string;
}

// Build only. The same catalog feeds the glossary checker and Crowdin sync.
function read<T>(name: string): T[] {
  return parse(readFileSync(`../../localization/${name}.csv`), { columns: true, bom: true });
}

export const languages = read<{ locale: string; language: string }>('locales')
  .sort((a, b) => a.language.localeCompare(b.language, 'en'));

export const glossaryPath = (locale: string) =>
  locale === 'en' ? '/glossary/' : `/glossary/${locale}/`;

const concepts = read<Concept>('glossary').sort((a, b) =>
  a.domain.localeCompare(b.domain, 'en') || a.english.localeCompare(b.english, 'en'));

export function glossary(locale: string) {
  const translations = new Map(read<Translation>(`locales/${locale}`).map(t => [t.id, t]));
  const entries = concepts.map(concept => {
    const translation = translations.get(concept.id);
    if (!translation) throw new Error(`Missing ${locale} glossary entry for ${concept.id}`);
    return { ...concept, ...translation };
  });
  return Map.groupBy(entries, entry => entry.domain);
}
