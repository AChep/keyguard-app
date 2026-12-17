import { expect, test } from '@playwright/test';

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
  await expect(term.locator('summary bdi')).toHaveText('Ключ доступу');
  await expect(term.locator('dd bdi')).toContainText('Ключ допуску');
  await term.getByRole('button', { name: 'Copy link' }).click();
  await expect(page.locator('body')).toHaveAttribute('data-copied', page.url());
  await term.locator('summary').click();
  await expect(page).toHaveURL(/\/glossary\/uk\/$/);
});

test('opens a shared term and fits right-to-left translations and long keys', async ({ page }) => {
  await page.goto('/glossary/ar/#vault.view');
  const term = page.locator('details[id="vault.view"]');
  await expect(term.locator('summary')).toBeInViewport();
  await expect(term.locator('dd bdi[lang="ar"]')).toHaveText(['الخزانة', 'قبو']);
  await page.getByRole('searchbox').fill('الخزنة');
  await expect(page.locator('#terms details:visible').first()).toHaveId('vault.view');
  await page.getByRole('searchbox').fill('access.app_password');
  await page.locator('details[id="access.app_password"] summary').click();
  await expect(page.getByText('autofill_unlock_password_out_of_memory', { exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});
