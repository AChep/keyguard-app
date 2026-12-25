import { expect, test } from '@playwright/test';

test('search opens matching answers and preserves other parameters and the anchor', async ({ page }) => {
  await page.goto('/native-accounts/?from=search&highlight=relays#last-device');
  await expect(page.locator('#relay')).toHaveAttribute('open', '');
  await expect(page.locator('#last-device')).toHaveAttribute('open', '');
  await expect(page).toHaveURL(/\/native-accounts\/\?from=search#last-device$/);
  await page.evaluate(() => { location.hash = 'format-title'; });
  await expect(page.locator('#format-title')).toHaveAttribute('open', '');
});

test('a search hit opens the answer and leaves the page outline closed', async ({ page }) => {
  await page.goto('/docs/protocol/keys/?highlight=key');
  const outline = page.locator('.prose-doc details[data-pagefind-ignore]');
  await expect(outline).toHaveCount(1);
  await expect(outline).not.toHaveAttribute('open', '');
  await expect(page.locator('.prose-doc details[open]').first()).toBeVisible();
  await expect(page).toHaveURL(/\/docs\/protocol\/keys\/$/);
});
