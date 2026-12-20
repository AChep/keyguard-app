import { test, expect } from '@playwright/test';

test.use({ trace: 'off' });

test('the receiver follows the homepage theme without writing a preference', async ({ page, context }) => {
  const home = await context.newPage();
  await home.goto('/');
  const toggle = home.getByRole('button', { name: 'Change color theme' });
  await toggle.click(); // System → light
  await page.emulateMedia({ colorScheme: 'dark' });
  await page.goto('/receive/');
  const root = page.locator('html');
  await expect(root).toHaveCSS('color-scheme', 'light');
  await expect(root).not.toHaveClass(/\bdark\b/);
  expect(await page.evaluate(() => localStorage.getItem('theme'))).toBe('light');

  await page.emulateMedia({ colorScheme: 'light' });
  await toggle.click(); // Light → dark, while the receiver is open
  await expect(root).toHaveClass(/\bdark\b/);
  await page.reload();
  await expect(root).toHaveCSS('color-scheme', 'dark');
  expect(await page.evaluate(() => localStorage.getItem('theme'))).toBe('dark');

  await toggle.click(); // Dark → system
  await expect(root).toHaveCSS('color-scheme', 'light');
  await page.emulateMedia({ colorScheme: 'dark' });
  await expect(root).toHaveClass(/\bdark\b/);
  expect(await page.evaluate(() => [localStorage.length, sessionStorage.length])).toEqual([0, 0]);
});

test('the receiver follows the system when storage is blocked', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(window, 'localStorage', {
      get() { throw new DOMException('Storage blocked', 'SecurityError'); },
    });
  });
  await page.emulateMedia({ colorScheme: 'dark' });
  await page.goto('/receive/');
  await expect(page.locator('html')).toHaveClass(/\bdark\b/);
  await expect(page.getByRole('button', { name: 'Show QR code' })).toBeEnabled();
  await page.emulateMedia({ colorScheme: 'light' });
  await expect(page.locator('html')).not.toHaveClass(/\bdark\b/);
});

test('the site header and background work without inline code or a valid theme', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' });
  await page.addInitScript(() => {
    localStorage.setItem('theme', 'unknown');
    document.addEventListener('securitypolicyviolation', event => {
      document.documentElement.dataset.blocked = event.violatedDirective;
    });
  });
  await page.goto('/receive/');
  const header = page.getByRole('banner');
  await expect(header.getByRole('link', { name: 'Documentation' })).toHaveAttribute('href', '/docs/');
  await expect(header.getByRole('link', { name: 'Get Keyguard' })).toHaveAttribute('href', '/download/');
  await expect(page.locator('html')).toHaveClass(/\bdark\b/);
  const background = page.locator('canvas[data-hero-keystream]');
  await expect(background).toHaveAttribute('aria-hidden', 'true');
  await expect.poll(() => background.evaluate((canvas: HTMLCanvasElement) =>
    canvas.getContext('2d')!.getImageData(0, 0, canvas.width, canvas.height).data.some(byte => byte !== 0)
  )).toBe(true);

  const seal = page.locator('#illustration [data-scene="start"] .seal');
  await expect(seal).toHaveCSS('animation-name', 'none');
  await page.emulateMedia({ colorScheme: 'light', reducedMotion: 'no-preference' });
  await expect(page.locator('html')).not.toHaveClass(/\bdark\b/);
  await expect(seal).toHaveCSS('animation-name', 'seal');
  await expect(page.locator('#illustration .download-arrow')).toHaveCSS('animation-name', 'none');
  expect(await page.evaluate(() => localStorage.getItem('theme'))).toBe('unknown');
  await expect(page.locator('style, [style], script:not([src])')).toHaveCount(0);
  await expect(page.locator('html')).not.toHaveAttribute('data-blocked');
});

test('the isolated receiver connects only on demand and forgets canceled and expired invitations', async ({ page, isMobile }) => {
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
  if (isMobile) await page.setViewportSize({ width: 320, height: 568 });
  await page.goto('/receive/');
  const instructions = page.locator('#instructions');
  const introduction = await instructions.innerText();
  const start = page.getByRole('button', { name: 'Show QR code' });
  await expect(start).toBeEnabled();
  const devices = page.locator('#illustration');
  const scene = devices.locator('[data-scene]:not(.hidden)');
  await expect(devices).toBeVisible();
  await expect(scene).toHaveAttribute('data-scene', 'start');
  await expect(progress).toBeHidden();
  expect(connections).toBe(0);
  await start.click();
  await expect(page.locator('#qr')).toBeInViewport({ ratio: 1 });
  await expect(devices).toBeHidden();
  await expect(scene).toHaveCount(0);
  await expect(progress).toBeHidden();
  expect(connections).toBe(1);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.getByRole('button', { name: 'Cancel' }).click();
  await expect(instructions).toHaveText(introduction);
  await expect(devices).toBeVisible();
  await expect(scene).toHaveAttribute('data-scene', 'start');
  await expect(progress).toBeHidden();
  await expect(page.locator('#qr')).toBeHidden();
  await expect(page.locator('#qr')).toHaveAttribute('width', '0');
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
