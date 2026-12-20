import { test, expect } from '@playwright/test';

test.use({ trace: 'off' });

test('the isolated receiver connects only on demand and forgets canceled and expired invitations', async ({ page }) => {
  const errors: string[] = [];
  const external: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('request', request => {
    if (new URL(request.url()).hostname !== '127.0.0.1') external.push(request.url());
  });
  let connections = 0;
  const progress = page.getByRole('progressbar');
  await page.routeWebSocket('wss://relay.keyguard.dev/v1/ws', async socket => {
    connections++;
    await expect(progress).toBeVisible();
    await expect(progress).toHaveAccessibleName('Connecting…');
    await expect(progress).not.toHaveAttribute('value');
    socket.onMessage(raw => {
      const { t, room } = JSON.parse(String(raw));
      if (t === 'join') socket.send(JSON.stringify({ t: 'joined', room, peers: [] }));
    });
    socket.send(JSON.stringify({
      t: 'welcome', v: 1, features: ['room-forward'], limits: { maxMessageBytes: 65536 },
    }));
  });

  await page.clock.install();
  await page.goto('/receive/');
  const instructions = page.locator('#instructions');
  const introduction = await instructions.innerText();
  const start = page.getByRole('button', { name: 'Show QR code' });
  await expect(start).toBeEnabled();
  await expect(progress).toBeHidden();
  expect(connections).toBe(0);
  await start.click();
  await expect(page.locator('#qr')).toBeVisible();
  await expect(progress).toBeHidden();
  expect(connections).toBe(1);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.getByRole('button', { name: 'Cancel' }).click();
  await expect(instructions).toHaveText(introduction);
  await expect(progress).toBeHidden();
  await expect(page.locator('#qr')).toBeHidden();
  expect(await page.locator('canvas').getAttribute('width')).toBe('0');
  await page.reload();
  await expect(start).toBeEnabled();
  expect(connections).toBe(1);
  expect(await page.evaluate(() => [localStorage.length, sessionStorage.length])).toEqual([0, 0]);
  await start.click();
  await expect(page.locator('#qr')).toBeVisible();
  await page.clock.fastForward(121_000);
  await expect(start).toBeEnabled();
  await expect(page.locator('#qr')).toBeHidden();
  await expect(page.locator('#qr')).toHaveAttribute('width', '0');
  expect(connections).toBe(2);
  expect(external).toEqual([]);
  expect(errors).toEqual([]);
});

test('framed receiver cannot start a transfer', async ({ page }) => {
  await page.route('**/test-parent', route => route.fulfill({
    contentType: 'text/html',
    body: '<iframe src="/receive/"></iframe>',
  }));
  await page.goto('/test-parent');
  const frame = page.frameLocator('iframe');
  await expect(frame.locator('#status')).toContainText('directly');
  await expect(frame.getByRole('button', { name: 'Show QR code' })).toBeDisabled();
});
