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

  const guide = page.getByRole('region', { name: 'How it works' });
  await guide.getByText('What can the relay see?').click();
  const answer = guide.locator('details[open] p');
  await expect(answer).toBeVisible();
  await expect(answer).toHaveCSS('animation-name', 'none');
  await page.emulateMedia({ colorScheme: 'light', reducedMotion: 'no-preference' });
  await expect(page.locator('html')).not.toHaveClass(/\bdark\b/);
  await expect(answer).toHaveCSS('animation-name', 'reveal');
  await expect(page.locator('#illustration .download-arrow')).toHaveCSS('animation-name', 'none');
  expect(await page.evaluate(() => localStorage.getItem('theme'))).toBe('unknown');
  await expect(page.locator('style, [style], script:not([src])')).toHaveCount(0);
  await expect(page.locator('html')).not.toHaveAttribute('data-blocked');
});

test('the phone pairing field opts out of browser and password manager autofill', async ({ page }) => {
  await page.goto('/receive/');
  const digits = page.getByLabel('Six digits from the app');
  await expect(digits).toHaveAttribute('autocomplete', 'off');
  await expect(digits).toHaveAttribute('data-keyguard-ignore', '');
  await expect(digits).toHaveAttribute('data-1p-ignore', '');
  await expect(digits).toHaveAttribute('data-bwignore', 'true');
  await expect(digits).toHaveAttribute('data-lpignore', 'true');
  await expect(digits).toHaveAttribute('data-protonpass-ignore', 'true');
  await expect(digits).toHaveAttribute('data-form-type', 'other');
  await expect(digits).toContainClass('keeper-ignore');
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
  const guide = page.locator('#guide');
  const devices = page.locator('#illustration');
  const scene = devices.locator('[data-scene]:not(.hidden)');
  await page.routeWebSocket('wss://relay.keyguard.dev/v1/ws', async socket => {
    connections++;
    await expect(guide).toBeHidden();
    await expect(devices).toBeVisible();
    await expect(scene).toHaveAttribute('data-scene', 'connecting');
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
  await expect(guide).toBeVisible();
  await expect(devices).toBeHidden();
  await expect(start).toBeInViewport({ ratio: 1 });
  await expect(guide.getByText(/keyguard\.dev\/receive\//)).toBeVisible();
  await expect(guide.getByText('Vault → More → Send to another device', { exact: true })).toBeVisible();
  await expect(guide.getByRole('link', { name: 'Send to another device guide' })).toHaveAttribute('href', '/docs/send-to-another-device/');
  await guide.getByText('What do the six digits verify?').press('Enter');
  await expect(guide.getByText(/who controls the browser/)).toBeVisible();
  await guide.getByText('What does this tab keep?').click();
  await expect(guide.getByText(/five minutes/)).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await expect(progress).toBeHidden();
  expect(connections).toBe(0);
  await start.click();
  await expect(page.locator('#qr')).toBeInViewport({ ratio: 1 });
  await expect(guide).toBeHidden();
  await expect(devices).toBeHidden();
  await expect(scene).toHaveCount(0);
  await expect(progress).toBeHidden();
  expect(connections).toBe(1);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.getByRole('button', { name: 'Cancel' }).click();
  await expect(instructions).toHaveText(introduction);
  await expect(guide).toBeVisible();
  await expect(devices).toBeHidden();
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
  await expect(guide).toBeVisible();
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
