import type { DownloadPlatform } from './consts';

// Per-platform accent colors on the Download page, in the style of FEATURE_VISUALS.
// Class strings are written as full literals so Tailwind's scanner keeps them.
export interface PlatformVisual {
  // Logo chip background.
  chip: string;
  // Logo color.
  ink: string;
  // Tint for the platform panel and terminal commands.
  accent: string;
}

export const PLATFORM_VISUALS: Record<DownloadPlatform['id'], PlatformVisual> = {
  android: {
    chip: 'bg-green-500/15',
    ink: 'text-green-600 dark:text-green-400',
    accent: '#b8efd9',
  },
  'wear-os': {
    chip: 'bg-violet-500/15',
    ink: 'text-violet-600 dark:text-violet-400',
    accent: '#e0d4ff',
  },
  linux: {
    chip: 'bg-amber-500/15',
    ink: 'text-amber-600 dark:text-amber-400',
    accent: '#ffe5ac',
  },
  macos: {
    chip: 'bg-rose-500/15',
    ink: 'text-rose-600 dark:text-rose-400',
    accent: '#ffcfda',
  },
  windows: {
    chip: 'bg-blue-500/15',
    ink: 'text-blue-600 dark:text-blue-400',
    accent: '#bcdfff',
  },
  browser: {
    chip: 'bg-cyan-500/15',
    ink: 'text-cyan-600 dark:text-cyan-400',
    accent: '#b6eaf5',
  },
};
