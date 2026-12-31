import type { Locale } from '../i18n/types';

export interface SequenceSlot {
  id: 'seq-01-open' | 'seq-02-rotate' | 'seq-03-mini' | 'seq-04-fullscreen';
  label: string;
  enabled: boolean;
  desktopBasePath: string;
  mobileBasePath: string;
  framePattern: string;
  frameCount: number;
  fps: number;
  /** Scroll progress range inside the 0..1 continuous timeline */
  startProgress: number;
  endProgress: number;
  batchSize: number;
  /** Progress threshold at which background keyframe preloading begins */
  preloadAt: number;
  desktopWidth: number;
  desktopHeight: number;
  mobileWidth: number;
  mobileHeight: number;
}

/**
 * Dual-resolution real-device frame-sequence manifest sliced from one unbroken
 * SystemUI Demo-Mode recording on Android 16:
 * Open floating window -> rotate landscape/portrait -> mini window -> expand back to fullscreen.
 */
export const SHOWCASE_MANIFEST: SequenceSlot[] = [
  {
    id: 'seq-01-open',
    label: 'Fullscreen MiniWindow app swipe-up from bottom edge to floating window',
    enabled: true,
    desktopBasePath: '/showcase/seq-01-open/desktop',
    mobileBasePath: '/showcase/seq-01-open/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 45,
    fps: 18,
    startProgress: 0.14,
    endProgress: 0.34,
    batchSize: 10,
    preloadAt: 0.01,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
  {
    id: 'seq-02-rotate',
    label: 'Top action menu switching MiniWindow floating window between portrait and landscape',
    enabled: true,
    desktopBasePath: '/showcase/seq-02-rotate/desktop',
    mobileBasePath: '/showcase/seq-02-rotate/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 56,
    fps: 16,
    startProgress: 0.34,
    endProgress: 0.56,
    batchSize: 10,
    preloadAt: 0.2,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
  {
    id: 'seq-03-mini',
    label: 'Minimize MiniWindow floating window into compact corner mini window',
    enabled: true,
    desktopBasePath: '/showcase/seq-03-mini/desktop',
    mobileBasePath: '/showcase/seq-03-mini/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 35,
    fps: 18,
    startProgress: 0.56,
    endProgress: 0.74,
    batchSize: 10,
    preloadAt: 0.42,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
  {
    id: 'seq-04-fullscreen',
    label: 'Restore mini window and expand MiniWindow smoothly back to fullscreen',
    enabled: true,
    desktopBasePath: '/showcase/seq-04-fullscreen/desktop',
    mobileBasePath: '/showcase/seq-04-fullscreen/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 40,
    fps: 20,
    startProgress: 0.74,
    endProgress: 0.92,
    batchSize: 10,
    preloadAt: 0.6,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
];

export const SHOWCASE_MANIFEST_EN: SequenceSlot[] = [
  {
    id: 'seq-01-open',
    label: 'Fullscreen MiniWindow app swipe-up from bottom edge to floating window (English)',
    enabled: true,
    desktopBasePath: '/showcase/en/seq-01-open/desktop',
    mobileBasePath: '/showcase/en/seq-01-open/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 45,
    fps: 18,
    startProgress: 0.14,
    endProgress: 0.34,
    batchSize: 10,
    preloadAt: 0.01,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
  {
    id: 'seq-02-rotate',
    label: 'Top action menu switching MiniWindow floating window between portrait and landscape (English)',
    enabled: true,
    desktopBasePath: '/showcase/en/seq-02-rotate/desktop',
    mobileBasePath: '/showcase/en/seq-02-rotate/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 56,
    fps: 16,
    startProgress: 0.34,
    endProgress: 0.56,
    batchSize: 10,
    preloadAt: 0.2,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
  {
    id: 'seq-03-mini',
    label: 'Minimize MiniWindow floating window into compact corner mini window (English)',
    enabled: true,
    desktopBasePath: '/showcase/en/seq-03-mini/desktop',
    mobileBasePath: '/showcase/en/seq-03-mini/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 30,
    fps: 18,
    startProgress: 0.56,
    endProgress: 0.74,
    batchSize: 10,
    preloadAt: 0.42,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
  {
    id: 'seq-04-fullscreen',
    label: 'Restore mini window and expand MiniWindow smoothly back to fullscreen (English)',
    enabled: true,
    desktopBasePath: '/showcase/en/seq-04-fullscreen/desktop',
    mobileBasePath: '/showcase/en/seq-04-fullscreen/mobile',
    framePattern: 'frame_%04d.webp',
    frameCount: 44,
    fps: 20,
    startProgress: 0.74,
    endProgress: 0.92,
    batchSize: 10,
    preloadAt: 0.6,
    desktopWidth: 540,
    desktopHeight: 1200,
    mobileWidth: 360,
    mobileHeight: 800,
  },
];

export function getShowcaseManifest(locale: Locale): SequenceSlot[] {
  return locale === 'en' ? SHOWCASE_MANIFEST_EN : SHOWCASE_MANIFEST;
}

export function formatSequenceFrameUrl(
  slot: SequenceSlot,
  index: number,
  isMobile: boolean
): string {
  const basePath = isMobile ? slot.mobileBasePath : slot.desktopBasePath;
  const padded = String(index).padStart(4, '0');
  const filename = slot.framePattern.replace('%04d', padded);
  return `${basePath}/${filename}`;
}
