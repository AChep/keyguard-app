import { expect, test } from '@playwright/test';

test('account card footers align even with uneven copy', async ({ page }) => {
  await page.goto('/');
  const footers = page.locator('#accounts .best-for');
  await expect(footers).toHaveCount(3);
  await page.evaluate(() => document.fonts.ready);
  for (const width of [768, 1280]) {
    await page.setViewportSize({ width, height: 900 });
    const tops = await footers.evaluateAll(rows => rows.map(row => row.getBoundingClientRect().top));
    expect(Math.max(...tops) - Math.min(...tops), 'footer positions at ' + width).toBeLessThanOrEqual(1);
  }
});

test('resuming near the end keeps the delivered item visible', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'no-preference' });
  await page.goto('/native-accounts/');
  const group = page.locator('[data-delivery]');
  await group.scrollIntoViewIfNeeded();
  await expect(group.locator('.playback')).toBeVisible();
  const time = await group.evaluate(root => {
    const scene = root.querySelector('label:has(:checked) + div .scene')!;
    const button = root.querySelector('button')!;
    const received = scene.querySelector('.received')!.getAnimations()[0];
    const end = Number(received.effect!.getComputedTiming().endTime);
    for (const animation of scene.getAnimations({ subtree: true })) animation.currentTime = end + 100;
    button.click();
    button.click();
    return { end, after: Number(received.currentTime) };
  });
  expect(time.after).toBeGreaterThanOrEqual(time.end);
});
