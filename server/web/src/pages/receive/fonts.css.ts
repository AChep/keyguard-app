import type { APIRoute } from 'astro';
import { fontData } from 'astro:assets';

// Astro's Font component emits inline styles. Serve the same local faces as
// a stylesheet so the receiver can keep style-src 'self'.
export const GET: APIRoute = () => {
  const css = Object.entries(fontData).map(([variable, faces]) => {
    const family = variable.slice(2);
    const latin = faces.filter(face => face.subset === 'latin');
    const rules = latin.map(({ src, weight, style }) =>
      `@font-face{font-family:${family};src:url("${src[0].url}");font-weight:${weight};font-style:${style};font-display:swap}`
    );
    return `:root{${variable}:${family}}\n${rules.join('\n')}`;
  });
  return new Response(css.join('\n'), { headers: { 'Content-Type': 'text/css' } });
};
