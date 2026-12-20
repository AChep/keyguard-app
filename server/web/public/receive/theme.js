// Run before first paint. The site's theme is the only stored value the receiver reads.
(() => {
  const system = matchMedia('(prefers-color-scheme: dark)');

  function applyTheme() {
    let theme;
    try {
      theme = localStorage.getItem('theme');
    } catch {
      // Storage can be disabled even when the receiver is available.
    }
    const dark = theme === 'dark' || (theme !== 'light' && system.matches);
    document.documentElement.classList.toggle('dark', dark);
  }

  applyTheme();
  system.addEventListener('change', applyTheme);
  window.addEventListener('storage', event => {
    if (event.key === 'theme' || event.key === null) applyTheme();
  });
})();
