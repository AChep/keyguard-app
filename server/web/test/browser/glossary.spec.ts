import { readFileSync } from 'node:fs';
import { expect, test } from '@playwright/test';
import { parse } from 'csv-parse/sync';

/** A row of the catalog, which translators edit: the pages show what it holds. */
function row(catalog: string, id: string): Record<string, string> {
  const rows: Record<string, string>[] = parse(readFileSync(`../../localization/${catalog}.csv`), { columns: true, bom: true });
  return rows.find(it => it.id === id)!;
}

/** The lists of a translation's variants and words to avoid, as a term shows them. */
const guidance = (translation: Record<string, string>) =>
  [translation.variants, translation.avoid_in_context].filter(Boolean).map(it => it.split('|').join(', '));

test('finds terms by name, alias and resource key, then clears both filters', async ({ page }) => {
  await page.goto('/glossary/');
  const search = page.getByRole('searchbox', { name: 'Search glossary' });
  const topic = page.getByRole('combobox', { name: 'Topic' });
  const results = page.locator('#terms details:visible');
  const first = results.first();
  const initial = await first.getAttribute('id');

  await search.fill('PASSKEY');
  await expect(first).toHaveId('access.passkey');
  await search.fill('Master password');
  await expect(first).toHaveId('access.master_password');
  await search.fill('passkey_create_header');
  await expect(results).toHaveCount(1);
  await expect(first).toHaveId('access.passkey');
  await topic.selectOption({ label: 'Accounts and authentication' });
  await page.getByRole('button', { name: 'Clear filters' }).click();
  await expect(topic).toHaveValue('');
  await expect(search).toHaveValue('');
  await expect(first).toHaveId(initial!);
});

test('keeps a term across languages and copies a filter-independent link', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: (url: string) => { document.body.dataset.copied = url; } },
    });
  });
  await page.goto('/glossary/');
  const search = page.getByRole('searchbox', { name: 'Search glossary' });
  await search.fill('Passkey');
  const term = page.locator('details[id="access.passkey"]');
  await term.locator('summary').click();
  await expect(page).toHaveURL(/#access\.passkey$/);
  await page.getByRole('combobox', { name: 'Language' }).selectOption({ label: 'Ukrainian' });
  await expect(page).toHaveURL(/\/glossary\/uk\/#access\.passkey$/);
  await expect(search).toHaveValue('Passkey');
  const passkey = row('locales/uk', 'access.passkey');
  await expect(term.locator('summary bdi')).toHaveText(passkey.preferred);
  await expect(term.locator('dd bdi')).toHaveText(guidance(passkey));
  await term.getByRole('button', { name: 'Copy link' }).click();
  await expect(page.locator('body')).toHaveAttribute('data-copied', page.url());
  await term.locator('summary').click();
  await expect(page).toHaveURL(/\/glossary\/uk\/$/);
});

test('opens a shared term and fits right-to-left translations and long keys', async ({ page }) => {
  await page.goto('/glossary/ar/#vault.view');
  const term = page.locator('details[id="vault.view"]');
  const vault = row('locales/ar', 'vault.view');
  await expect(term.locator('summary')).toBeInViewport();
  await expect(term.locator('dd bdi[lang="ar"]')).toHaveText(guidance(vault));
  await page.getByRole('searchbox').fill(vault.preferred);
  await expect(page.locator('#terms details:visible').first()).toHaveId('vault.view');
  await page.getByRole('searchbox').fill('access.app_password');
  const appPassword = page.locator('details[id="access.app_password"]');
  await appPassword.locator('summary').click();
  await expect(appPassword.locator('code').first()).toBeVisible();
  await expect(appPassword.locator('code')).toHaveText(row('glossary', 'access.app_password').examples.split(' '));
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});
