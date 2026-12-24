const path = '/download/';

export function devicePlatform() {
  const ua = navigator.userAgent;
  if (/iPhone|iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1)) return;
  if (/Android/.test(ua) && /Wear OS|Watch/i.test(ua)) return 'wear-os';
  if (/Android|CrOS/.test(ua)) return 'android';
  if (/Macintosh|Mac OS X/.test(ua)) return 'macos';
  if (/Windows/.test(ua)) return 'windows';
  if (/Linux/.test(ua)) return 'linux';
}

export function setupCopy(button: HTMLButtonElement) {
  const label = button.querySelector<HTMLElement>('.copy-label')!;
  let timeout: number;
  button.addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(button.dataset.code!);
      label.textContent = 'Copied';
    } catch {
      label.textContent = 'Copy failed';
    }
    clearTimeout(timeout);
    timeout = window.setTimeout(() => (label.textContent = 'Copy'), 1500);
  });
}

function readSteps(source: Element) {
  const picker = source.querySelector<HTMLTemplateElement>('#download-picker')!;
  source.append(picker.content);
  const platform = devicePlatform();
  const current = source.querySelector(`[data-platform-open="${platform}"]`);
  current?.setAttribute('data-current', '');
  current?.setAttribute('aria-description', 'This device');
  source.querySelectorAll<HTMLButtonElement>('.copy-btn').forEach(setupCopy);

  const sections = source.querySelectorAll<HTMLElement>('[data-download-step]');
  return new Map(Array.from(sections, (section) => [
    section.dataset.downloadStep!,
    {
      header: section.querySelector('header')!,
      title: section.querySelector<HTMLElement>('[tabindex="-1"]')!,
      options: section.querySelector<HTMLElement>('.options')!,
      accent: section.style.getPropertyValue('--platform-accent'),
    },
  ]));
}

async function fetchSteps() {
  const response = await fetch(path);
  if (!response.ok) throw new Error('Download page unavailable');
  const page = new DOMParser().parseFromString(await response.text(), 'text/html');
  return readSteps(page.body);
}

export function mountDownloadDialog(dialog: HTMLDialogElement) {
  const content = dialog.querySelector<HTMLElement>('.download-content')!;
  const art = dialog.querySelector('.download-art')!;
  if (document.querySelector('[data-download-steps]')) return;
  const fullPage = dialog.querySelector('form a') as HTMLAnchorElement;
  let activeHash = '';
  let steps: ReturnType<typeof readSteps>;
  let loading: ReturnType<typeof fetchSteps> | undefined;

  function show() {
    const step = steps.get(location.hash.slice(1)) ?? steps.get('')!;
    const previous = content.querySelector('header');
    const back = dialog.open && step === steps.get('');
    const returnTarget = back && Array.from(step.options.querySelectorAll('a'))
      .find((link) => link.hash === activeHash);

    if (dialog.open) dialog.dataset.direction = back ? 'back' : 'forward';
    else delete dialog.dataset.direction;
    previous?.remove();
    content.querySelector('.options')?.remove();
    content.style.setProperty('--platform-accent', step.accent);
    activeHash = location.hash;
    fullPage.href = path + activeHash;
    art.append(step.header);
    content.append(step.options);
    dialog.setAttribute('aria-labelledby', step.title.id);
    if (!dialog.open) dialog.showModal();
    content.scrollTop = 0;
    (returnTarget || step.title).focus();
  }

  // Each in-page visit adds at most two entries. Back retraces the steps,
  // while the close button skips both and restores the original URL.
  let depth = 0;

  const selector = 'a[href="/download/"], a[href^="/download/#"]';
  document.querySelectorAll<HTMLAnchorElement>(selector).forEach((link) => {
    if (!link.target) link.setAttribute('aria-haspopup', 'dialog');
  });
  document.addEventListener('click', async (event) => {
    if (event.defaultPrevented || event.button || event.metaKey || event.ctrlKey || event.altKey || event.shiftKey) return;
    const link = event.target instanceof Element && event.target.closest<HTMLAnchorElement>(selector);
    if (!link || link.target || link.hasAttribute('download')) return;
    event.preventDefault();
    const url = link.href;
    if (!steps) {
      if (loading) return;
      try {
        loading = fetchSteps();
        steps = await loading;
      } catch {
        location.assign(url);
        return;
      }
    }

    if (dialog.open && location.hash) {
      if (!link.hash && history.state?.fromPicker) {
        history.back();
        return;
      }
      history.replaceState(history.state, '', url);
    } else {
      history.pushState({ downloadDepth: ++depth, fromPicker: dialog.open }, '', url);
    }
    show();
  });

  window.addEventListener('popstate', () => {
    depth = history.state?.downloadDepth ?? 0;
    if (location.pathname === path && steps) show();
    else dialog.close();
  });

  let backdrop = false;
  dialog.addEventListener('pointerdown', (event) => (backdrop = event.target === dialog));
  dialog.addEventListener('click', (event) => {
    if (backdrop && event.target === dialog) dialog.close();
  });
  dialog.addEventListener('close', () => {
    if (dialog.open || location.pathname !== path) return;
    if (depth) history.go(-depth);
  });
}
