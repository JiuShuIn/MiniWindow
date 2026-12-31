import gsap from 'gsap';
import { ScrollTrigger } from 'gsap/ScrollTrigger';
import {
  formatSequenceFrameUrl,
  getShowcaseManifest,
  type SequenceSlot,
} from '../data/showcaseManifest';
import { attachCinemaScrollLimiter } from './cinemaScrollLimiter';

gsap.registerPlugin(ScrollTrigger);

interface ActRange {
  id: 'open' | 'rotate' | 'mini' | 'fullscreen';
  start: number;
  end: number;
  wordFromX: number;
  wordToX: number;
}

const ACT_RANGES: ActRange[] = [
  { id: 'open', start: 0.14, end: 0.34, wordFromX: 90, wordToX: -90 },
  { id: 'rotate', start: 0.34, end: 0.56, wordFromX: -110, wordToX: 110 },
  { id: 'mini', start: 0.56, end: 0.74, wordFromX: 85, wordToX: -85 },
  { id: 'fullscreen', start: 0.74, end: 0.92, wordFromX: -70, wordToX: 70 },
];

/**
 * Dual-resolution, keyframe-first frame-sequence canvas scrubber backed by `SHOWCASE_MANIFEST`.
 * Plays one unbroken SystemUI Demo-Mode take across [0.14, 0.92]:
 * Full swipe-up open -> rotate portrait/landscape -> mini window -> expand back to fullscreen.
 */
class SequenceCanvasController {
  private canvas: HTMLCanvasElement | null;
  private ctx: CanvasRenderingContext2D | null;
  private activeSlots: SequenceSlot[];
  private frames = new Map<string, (HTMLImageElement | null)[]>();
  private requested = new Set<string>();
  private failedRetries = new Map<string, number>();
  private preloadPhase = new Map<string, number>();
  private isMobileTier: boolean;
  private lastPaintedKey = '';
  private lastProgress = -1;
  private firstStart = 0.14;
  private lastEnd = 0.92;

  constructor(canvas: HTMLCanvasElement | null, manifest: SequenceSlot[]) {
    this.canvas = canvas;
    this.ctx = canvas ? canvas.getContext('2d', { alpha: false }) : null;
    this.activeSlots = manifest.filter((s) => s.enabled && s.frameCount > 0);
    this.isMobileTier = window.innerWidth < 768;

    if (this.activeSlots.length > 0) {
      this.firstStart = Math.min(...this.activeSlots.map((s) => s.startProgress));
      this.lastEnd = Math.max(...this.activeSlots.map((s) => s.endProgress));
    }

    if (this.hasActiveSequences) {
      this.requestFrame(this.activeSlots[0], 0);
    }
  }

  get hasActiveSequences(): boolean {
    return this.activeSlots.length > 0 && !!this.canvas && !!this.ctx;
  }

  syncTier() {
    const nextMobile = window.innerWidth < 768;
    if (nextMobile === this.isMobileTier) return;
    this.isMobileTier = nextMobile;
    this.frames.clear();
    this.requested.clear();
    this.failedRetries.clear();
    this.preloadPhase.clear();
    this.lastPaintedKey = '';
    if (this.hasActiveSequences) {
      this.requestFrame(this.activeSlots[0], 0);
      if (this.lastProgress >= this.firstStart && this.lastProgress <= this.lastEnd + 0.025) {
        this.update(this.lastProgress);
      }
    }
  }

  private ensureArray(slot: SequenceSlot): (HTMLImageElement | null)[] {
    let arr = this.frames.get(slot.id);
    if (!arr) {
      arr = new Array(slot.frameCount).fill(null);
      this.frames.set(slot.id, arr);
    }
    return arr;
  }

  private requestFrame(slot: SequenceSlot, zeroIdx: number) {
    const tier = this.isMobileTier;
    const key = `${tier ? 'm' : 'd'}:${slot.id}:${zeroIdx}`;
    if (this.requested.has(key)) return;
    this.requested.add(key);

    const arr = this.ensureArray(slot);
    const img = new Image();
    img.decoding = 'async';
    img.src = formatSequenceFrameUrl(slot, zeroIdx + 1, tier);
    img.onload = () => {
      if (tier !== this.isMobileTier) return;
      arr[zeroIdx] = img;
      if (this.lastProgress >= this.firstStart && this.lastProgress <= this.lastEnd + 0.025) {
        this.update(this.lastProgress);
      }
    };
    img.onerror = () => {
      if (tier !== this.isMobileTier) return;
      const retries = this.failedRetries.get(key) ?? 0;
      if (retries >= 2) return;
      this.failedRetries.set(key, retries + 1);
      window.setTimeout(() => {
        if (tier === this.isMobileTier) {
          this.requested.delete(key);
        }
      }, 4000);
    };
  }

  private runProgressivePreload(progress: number) {
    for (const slot of this.activeSlots) {
      const phase = this.preloadPhase.get(slot.id) ?? 0;
      if (phase < 1 && progress >= slot.preloadAt) {
        this.preloadPhase.set(slot.id, 1);
        for (let i = 0; i < slot.frameCount; i += 4) {
          this.requestFrame(slot, i);
        }
        this.requestFrame(slot, slot.frameCount - 1);
      }
      if (phase < 2 && progress >= slot.preloadAt + 0.08) {
        this.preloadPhase.set(slot.id, 2);
        for (let i = 0; i < slot.frameCount; i++) {
          this.requestFrame(slot, i);
        }
      }
    }
  }

  private resizeCanvas(slot: SequenceSlot) {
    if (!this.canvas) return;
    const w = this.isMobileTier ? slot.mobileWidth : slot.desktopWidth;
    const h = this.isMobileTier ? slot.mobileHeight : slot.desktopHeight;
    if (this.canvas.width !== w || this.canvas.height !== h) {
      this.canvas.width = w;
      this.canvas.height = h;
      this.lastPaintedKey = '';
    }
  }

  private findNearestLoaded(
    slot: SequenceSlot,
    targetIdx: number
  ): { frame: HTMLImageElement; idx: number } | null {
    const arr = this.frames.get(slot.id);
    if (!arr) return null;
    const direct = arr[targetIdx];
    if (direct && direct.complete && direct.naturalWidth > 0) {
      return { frame: direct, idx: targetIdx };
    }
    for (let dist = 1; dist < slot.frameCount; dist++) {
      const left = targetIdx - dist;
      const right = targetIdx + dist;
      if (left >= 0 && arr[left]?.complete && arr[left]!.naturalWidth > 0) {
        return { frame: arr[left]!, idx: left };
      }
      if (right < slot.frameCount && arr[right]?.complete && arr[right]!.naturalWidth > 0) {
        return { frame: arr[right]!, idx: right };
      }
    }
    return null;
  }

  update(progress: number) {
    this.lastProgress = progress;
    if (!this.hasActiveSequences || !this.canvas || !this.ctx) return;

    this.runProgressivePreload(progress);

    const slot = this.activeSlots.find(
      (s) => progress >= s.startProgress && progress <= s.endProgress
    );

    if (!slot) {
      if (progress < this.firstStart) {
        this.canvas.style.opacity = '0';
      } else if (progress > this.lastEnd) {
        const fadeOut = Math.max(0, 1 - (progress - this.lastEnd) / 0.025);
        this.canvas.style.opacity = fadeOut.toFixed(3);
      } else {
        this.canvas.style.opacity = '0';
      }
      return;
    }

    const local = Math.min(
      1,
      Math.max(0, (progress - slot.startProgress) / (slot.endProgress - slot.startProgress))
    );
    const targetIdx = Math.min(slot.frameCount - 1, Math.round(local * (slot.frameCount - 1)));

    const bStart = Math.max(0, targetIdx - 2);
    const bEnd = Math.min(slot.frameCount - 1, targetIdx + slot.batchSize);
    for (let i = bStart; i <= bEnd; i++) {
      this.requestFrame(slot, i);
    }

    const found = this.findNearestLoaded(slot, targetIdx);
    if (!found) {
      this.canvas.style.opacity = '0';
      return;
    }

    this.resizeCanvas(slot);
    const key = `${this.isMobileTier ? 'm' : 'd'}:${slot.id}:${found.idx}`;
    if (key !== this.lastPaintedKey) {
      this.lastPaintedKey = key;
      this.ctx.drawImage(found.frame, 0, 0, this.canvas.width, this.canvas.height);
    }
    this.canvas.style.opacity = '1';
  }
}

function initScrollCinema() {
  const section = document.querySelector<HTMLElement>('[data-cinema-root]');
  if (!section) return;

  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const stage = section.querySelector<HTMLElement>('[data-cinema-stage]');
  if (prefersReduced || !stage) {
    section.dataset.cinemaMode = 'static';
    return;
  }

  try {
    ScrollTrigger.config({ ignoreMobileResize: true });

    const titleWrap = section.querySelector<HTMLElement>('[data-cinema-title]');
    const titleEl = section.querySelector<HTMLElement>('.mw-cinema-title');
    const scrollCue = section.querySelector<HTMLElement>('[data-cinema-cue]');
    const ambient = section.querySelector<HTMLElement>('[data-cinema-ambient]');
    const spotlight = section.querySelector<HTMLElement>('[data-cinema-spotlight]');
    const phoneRig = section.querySelector<HTMLElement>('[data-cinema-phone]');
    const glint = section.querySelector<HTMLElement>('[data-cinema-glint]');
    const narrative = section.querySelector<HTMLElement>('[data-cinema-narrative]');
    const canvas = section.querySelector<HTMLCanvasElement>('[data-cinema-canvas]');

    const screenHome = section.querySelector<HTMLElement>('[data-screen="home"]');
    const screenSettled = section.querySelector<HTMLElement>('[data-screen="settled"]');

    const acts = ACT_RANGES.map((range) => {
      const root = section.querySelector<HTMLElement>(`[data-act="${range.id}"]`);
      return {
        ...range,
        root,
        word: section.querySelector<HTMLElement>(`[data-backdrop-word="${range.id}"]`),
        rule: root?.querySelector<HTMLElement>('[data-act-rule]') ?? null,
        ruleMobile: root?.querySelector<HTMLElement>('[data-act-rule-mobile]') ?? null,
        line1: root?.querySelector<HTMLElement>('[data-line-1]') ?? null,
        line2: root?.querySelector<HTMLElement>('[data-line-2]') ?? null,
        line1Mobile: root?.querySelector<HTMLElement>('[data-line-1-mobile]') ?? null,
        line2Mobile: root?.querySelector<HTMLElement>('[data-line-2-mobile]') ?? null,
        desc: root?.querySelector<HTMLElement>('[data-act-desc]') ?? null,
        descMobile: root?.querySelector<HTMLElement>('[data-act-desc-mobile]') ?? null,
        splitLeft: root?.querySelector<HTMLElement>('[data-split-left]') ?? null,
        splitRight: root?.querySelector<HTMLElement>('[data-split-right]') ?? null,
        dashFill: section.querySelector<HTMLElement>(`[data-dash-fill="${range.id}"]`),
      };
    });

    const locale = section.dataset.cinemaLocale === 'en' ? 'en' : 'zh-cn';
    const sequence = new SequenceCanvasController(canvas, getShowcaseManifest(locale));

    const updateDashes = (progress: number) => {
      for (const act of acts) {
        if (!act.dashFill) continue;
        let fill = 0;
        if (progress >= act.end) {
          fill = 1;
        } else if (progress >= act.start) {
          fill = Math.min(1, Math.max(0, (progress - act.start) / (act.end - act.start)));
        }
        act.dashFill.style.transform = `scaleY(${fill.toFixed(4)})`;
      }
    };

    const handleProgress = (progress: number) => {
      updateDashes(progress);
      if (sequence.hasActiveSequences) {
        sequence.update(progress);
      }
    };

    const resetBaseState = (initialScale: number, initialY: number, initialRotateX: number) => {
      gsap.set(titleWrap, { opacity: 1, scale: 1, y: 0 });
      if (titleEl) gsap.set(titleEl, { clearProps: 'letterSpacing' });
      gsap.set(scrollCue, { opacity: 1, y: 0 });
      gsap.set(ambient, { opacity: 0, scale: 0.72, x: 0, y: 0 });
      gsap.set(spotlight, { opacity: 0, scale: 0.85, x: 0, y: 0 });
      gsap.set(phoneRig, {
        opacity: 0,
        scale: initialScale,
        y: initialY,
        x: 0,
        rotateX: initialRotateX,
        rotateY: 0,
        rotateZ: 0,
      });
      if (glint) gsap.set(glint, { opacity: 0, xPercent: -35 });
      gsap.set(narrative, { opacity: 0 });
      gsap.set(screenHome, { opacity: 1 });
      gsap.set(screenSettled, { opacity: 0 });

      for (const act of acts) {
        gsap.set(act.root, { opacity: 0 });
        if (act.word) gsap.set(act.word, { opacity: 0, x: act.wordFromX, scale: 0.94 });
        if (act.rule) gsap.set(act.rule, { scaleX: 0, opacity: 0 });
        if (act.ruleMobile) gsap.set(act.ruleMobile, { scaleX: 0, opacity: 0 });
        if (act.line1) gsap.set(act.line1, { yPercent: 110 });
        if (act.line2) gsap.set(act.line2, { yPercent: 110 });
        if (act.line1Mobile) gsap.set(act.line1Mobile, { yPercent: 110 });
        if (act.line2Mobile) gsap.set(act.line2Mobile, { yPercent: 110 });
        if (act.desc) gsap.set(act.desc, { opacity: 0, y: 18 });
        if (act.descMobile) gsap.set(act.descMobile, { opacity: 0, y: 12 });
        if (act.splitLeft) gsap.set(act.splitLeft, { x: -36 });
        if (act.splitRight) gsap.set(act.splitRight, { x: 36 });
      }
      updateDashes(0);
    };

    const addMaskActChoreography = (
      tl: gsap.core.Timeline,
      act: (typeof acts)[number],
      enterAt: number,
      exitAt: number,
      wordScalePeak: number,
      isDesktop: boolean
    ) => {
      const span = exitAt + 3.8 - enterAt;
      if (act.word) {
        tl.fromTo(
          act.word,
          { x: isDesktop ? act.wordFromX : act.wordFromX * 0.25, opacity: 0, scale: 0.94 },
          { x: 0, opacity: 1, scale: wordScalePeak, duration: span * 0.5, ease: 'power1.out' },
          enterAt - 1
        ).to(
          act.word,
          { x: isDesktop ? act.wordToX : act.wordToX * 0.25, opacity: 0, scale: 1.04, duration: span * 0.5, ease: 'power1.in' },
          enterAt - 1 + span * 0.5
        );
      }

      tl.set(act.root, { opacity: 1 }, enterAt);

      if (act.id === 'fullscreen' && isDesktop) {
        // Desktop Split Flanking Headlines sliding symmetrically around the centered hero phone
        if (act.splitLeft) {
          tl.fromTo(
            act.splitLeft,
            { x: -36 },
            { x: 0, duration: 6, ease: 'power2.out' },
            enterAt + 3
          ).to(act.splitLeft, { x: -28, duration: 4, ease: 'power1.in' }, exitAt);
        }
        if (act.splitRight) {
          tl.fromTo(
            act.splitRight,
            { x: 36 },
            { x: 0, duration: 6, ease: 'power2.out' },
            enterAt + 3
          ).to(act.splitRight, { x: 28, duration: 4, ease: 'power1.in' }, exitAt);
        }
        if (act.line1) {
          tl.fromTo(act.line1, { yPercent: 110 }, { yPercent: 0, duration: 4.5, ease: 'power3.out' }, enterAt + 4)
            .to(act.line1, { yPercent: -110, duration: 3.2, ease: 'power2.in' }, exitAt + 0.2);
        }
        if (act.line2) {
          tl.fromTo(act.line2, { yPercent: 110 }, { yPercent: 0, duration: 4.5, ease: 'power3.out' }, enterAt + 5)
            .to(act.line2, { yPercent: -110, duration: 3.2, ease: 'power2.in' }, exitAt + 0.4);
        }
        if (act.rule) {
          tl.fromTo(act.rule, { scaleX: 0, opacity: 0 }, { scaleX: 1, opacity: 1, duration: 3.6, ease: 'power2.out' }, enterAt + 5.2)
            .to(act.rule, { scaleX: 0, opacity: 0, duration: 2.6, ease: 'power1.in' }, exitAt + 0.35);
        }
        if (act.desc) {
          tl.fromTo(act.desc, { opacity: 0, y: 16 }, { opacity: 1, y: 0, duration: 4, ease: 'power2.out' }, enterAt + 5.8)
            .to(act.desc, { opacity: 0, y: -12, duration: 3, ease: 'power1.in' }, exitAt + 0.5);
        }
      } else {
        const rule = !isDesktop && act.ruleMobile ? act.ruleMobile : act.rule;
        const l1 = !isDesktop && act.line1Mobile ? act.line1Mobile : act.line1;
        const l2 = !isDesktop && act.line2Mobile ? act.line2Mobile : act.line2;
        const desc = !isDesktop && act.descMobile ? act.descMobile : act.desc;

        if (l1) {
          tl.fromTo(l1, { yPercent: 110 }, { yPercent: 0, duration: 4.4, ease: 'power3.out' }, enterAt + 0.5)
            .to(l1, { yPercent: -110, duration: 3.1, ease: 'power2.in' }, exitAt + 0.2);
        }
        if (l2) {
          tl.fromTo(l2, { yPercent: 110 }, { yPercent: 0, duration: 4.4, ease: 'power3.out' }, enterAt + 1.5)
            .to(l2, { yPercent: -110, duration: 3.1, ease: 'power2.in' }, exitAt + 0.45);
        }
        if (rule) {
          tl.fromTo(rule, { scaleX: 0, opacity: 0 }, { scaleX: 1, opacity: 1, duration: 3.6, ease: 'power2.out' }, enterAt + 1.8)
            .to(rule, { scaleX: 0, opacity: 0, duration: 2.6, ease: 'power1.in' }, exitAt + 0.4);
        }
        if (desc) {
          tl.fromTo(desc, { opacity: 0, y: 18 }, { opacity: 1, y: 0, duration: 4.0, ease: 'power2.out' }, enterAt + 2.3)
            .to(desc, { opacity: 0, y: -12, duration: 2.9, ease: 'power1.in' }, exitAt + 0.55);
        }
      }

      tl.set(act.root, { opacity: 0 }, exitAt + 3.9);
    };

    const mm = gsap.matchMedia();
    let activeTrigger: ScrollTrigger | null = null;

    // -----------------------------------------------------------------------
    // DESKTOP (>= 1024px): Alternating Stage + Macro Camera Zoom + Split Climax
    // -----------------------------------------------------------------------
    mm.add('(min-width: 1024px)', () => {
      sequence.syncTier();
      resetBaseState(0.62, 110, 18);

      const rightX = () => Math.min(window.innerWidth * 0.168, 240);
      const leftX = () => -Math.min(window.innerWidth * 0.163, 232);
      const macroX = () => Math.min(window.innerWidth * 0.2, 288);
      const macroY = () => Math.min(window.innerHeight * 0.135, 122);

      const tl = gsap.timeline({
        defaults: { ease: 'none' },
        scrollTrigger: {
          trigger: section,
          pin: stage,
          pinSpacing: true,
          start: 'top top',
          end: () => `+=${Math.round(window.innerHeight * 5.6)}`,
          scrub: 0.45,
          anticipatePin: 1,
          invalidateOnRefresh: true,
          onUpdate: (self) => handleProgress(self.progress),
        },
      });

      tl.to({}, { duration: 100 }, 0);

      // 0–13.5%: Monumental Fly-Through Opening
      tl.to(scrollCue, { opacity: 0, y: 12, duration: 4.5, ease: 'power1.in' }, 0)
        .to(
          titleWrap,
          { scale: 2.55, y: -18, opacity: 0, duration: 12.5, ease: 'power2.in' },
          0.5
        )
        .to(ambient, { opacity: 0.85, scale: 1.05, duration: 12, ease: 'power2.out' }, 3)
        .to(spotlight, { opacity: 0.65, scale: 1, duration: 11, ease: 'power2.out' }, 4)
        .to(
          phoneRig,
          { opacity: 1, scale: 1.08, y: 0, rotateX: 0, duration: 11.5, ease: 'power2.out' },
          3
        );
      if (titleEl) {
        tl.to(titleEl, { letterSpacing: '0.06em', duration: 12.5, ease: 'power2.in' }, 0.5);
      }

      // Narrative shell fades in at Act 01 and fades cleanly into Finale
      tl.to(narrative, { opacity: 1, duration: 3.5, ease: 'power2.out' }, 13.5)
        .to(narrative, { opacity: 0, duration: 4.2, ease: 'power1.in' }, 92);

      // 14–34%: Act 01 (Open) — Push IN near center-right during swipe-up, then sweep Right
      tl.to(
        phoneRig,
        {
          x: () => rightX() * 0.55,
          y: -16,
          scale: 1.18,
          rotateY: -5,
          rotateX: 4,
          duration: 8,
          ease: 'power2.inOut',
        },
        14
      )
        .to(spotlight, { x: () => rightX() * 0.55, scale: 1.15, opacity: 0.88, duration: 8 }, 14)
        .to(
          phoneRig,
          {
            x: rightX,
            y: 0,
            scale: 0.96,
            rotateY: -10,
            rotateX: 0,
            duration: 11,
            ease: 'power2.inOut',
          },
          22
        )
        .to(spotlight, { x: rightX, scale: 1.0, opacity: 0.72, duration: 11 }, 22);
      if (glint) {
        tl.fromTo(glint, { opacity: 0, xPercent: -40 }, { opacity: 0.75, xPercent: 18, duration: 16 }, 14);
      }

      // 34–56%: Act 02 (Rotate) — Cross-stage sweep to LEFT + Macro Landscape Zoom
      tl.to(
        phoneRig,
        {
          x: leftX,
          y: 8,
          scale: 1.22,
          rotateY: 11,
          rotateX: 1,
          rotateZ: -1.5,
          duration: 10,
          ease: 'power2.inOut',
        },
        34
      )
        .to(spotlight, { x: leftX, y: -12, scale: 1.25, opacity: 0.95, duration: 10 }, 34)
        .to(ambient, { x: () => leftX() * 0.4, scale: 1.16, duration: 10 }, 34)
        .to(
          phoneRig,
          { scale: 1.0, y: 0, rotateY: 5, rotateX: 0, rotateZ: 0, duration: 9, ease: 'power2.inOut' },
          47
        )
        .to(spotlight, { scale: 1.02, opacity: 0.74, duration: 9 }, 47);
      if (glint) {
        tl.to(glint, { opacity: 0.85, xPercent: -28, duration: 11, ease: 'power2.inOut' }, 34)
          .to(glint, { opacity: 0.3, xPercent: 10, duration: 9 }, 47);
      }

      // 56–74%: Act 03 (Mini) — Sweep RIGHT + True Macro 1.38× Corner Mini-Window Close-Up
      tl.to(
        phoneRig,
        {
          x: macroX,
          y: macroY,
          scale: 1.38,
          rotateY: -8,
          rotateX: 3,
          duration: 10,
          ease: 'power2.inOut',
        },
        56
      )
        .to(
          spotlight,
          { x: () => macroX() * 0.82, y: -32, scale: 0.9, opacity: 0.92, duration: 10 },
          56
        )
        .to(ambient, { x: () => rightX() * 0.45, scale: 1.1, duration: 10 }, 56);
      if (glint) {
        tl.to(glint, { opacity: 0.7, xPercent: 25, duration: 10, ease: 'power2.inOut' }, 56);
      }

      // 74–92%: Act 04 (Fullscreen) — Pull-Back to Dead-Center -> Heroic Fullscreen Surge
      tl.to(
        phoneRig,
        {
          x: 0,
          y: 0,
          scale: 0.84,
          rotateY: 0,
          rotateX: 4,
          rotateZ: 0,
          duration: 8.5,
          ease: 'power2.inOut',
        },
        74
      )
        .to(spotlight, { x: 0, y: 0, scale: 1.05, opacity: 0.65, duration: 8.5 }, 74)
        .to(ambient, { x: 0, scale: 1.0, duration: 8.5 }, 74)
        .to(
          phoneRig,
          { scale: 1.06, y: -4, rotateX: 0, duration: 8.5, ease: 'power2.out' },
          82.5
        )
        .to(spotlight, { scale: 1.28, opacity: 0.9, duration: 8.5 }, 82.5)
        .to(screenSettled, { opacity: 1, duration: 2 }, 88.5);
      if (glint) {
        tl.to(glint, { opacity: 0.15, xPercent: 0, duration: 8.5 }, 74);
      }

      // 92–100%: Gentle Finale Settlement
      tl.to(phoneRig, { x: 0, y: 0, scale: 0.9, opacity: 0.92, duration: 7.5, ease: 'power2.inOut' }, 92)
        .to([ambient, spotlight], { opacity: 0, scale: 0.86, duration: 6 }, 93);

      // Mask-up typography + full-bleed counter-sweeping backdrop words
      addMaskActChoreography(tl, acts[0], 14.5, 30, 1.02, true);
      addMaskActChoreography(tl, acts[1], 34.5, 52, 1.03, true);
      addMaskActChoreography(tl, acts[2], 56.5, 70, 1.04, true);
      addMaskActChoreography(tl, acts[3], 74.5, 88, 1.01, true);

      activeTrigger = tl.scrollTrigger ?? null;

      return () => {
        if (activeTrigger === tl.scrollTrigger) activeTrigger = null;
        tl.kill();
      };
    });

    // -----------------------------------------------------------------------
    // TABLET (768px–1023px): Dramatic vertical zoom with safe clearances
    // -----------------------------------------------------------------------
    mm.add('(min-width: 768px) and (max-width: 1023px)', () => {
      sequence.syncTier();
      resetBaseState(0.72, 64, 12);

      const liftY = () => -Math.round(window.innerHeight * 0.09);

      const tl = gsap.timeline({
        defaults: { ease: 'none' },
        scrollTrigger: {
          trigger: section,
          pin: stage,
          pinSpacing: true,
          start: 'top top',
          end: () => `+=${Math.round(window.innerHeight * 4.8)}`,
          scrub: 0.45,
          anticipatePin: 1,
          invalidateOnRefresh: true,
          onUpdate: (self) => handleProgress(self.progress),
        },
      });

      tl.to({}, { duration: 100 }, 0);

      tl.to(scrollCue, { opacity: 0, y: 10, duration: 4.5 }, 0)
        .to(titleWrap, { scale: 2.0, y: -18, opacity: 0, duration: 12, ease: 'power2.in' }, 0.5)
        .to(ambient, { opacity: 0.8, scale: 1, duration: 11 }, 3.5)
        .to(spotlight, { opacity: 0.72, y: liftY, duration: 11 }, 4)
        .to(phoneRig, { opacity: 1, scale: 0.96, y: liftY, rotateX: 0, duration: 11.5, ease: 'power2.out' }, 3)
        .to(narrative, { opacity: 1, duration: 3.5 }, 13.5)
        .to(narrative, { opacity: 0, duration: 4 }, 92);

      tl.to(phoneRig, { scale: 1.12, rotateY: -4, duration: 8.5, ease: 'power2.inOut' }, 14)
        .to(phoneRig, { scale: 0.9, rotateY: 0, duration: 10.5, ease: 'power2.inOut' }, 22.5)
        .to(phoneRig, { scale: 1.14, rotateY: 5, duration: 10, ease: 'power2.inOut' }, 34)
        .to(phoneRig, { scale: 0.94, rotateY: 0, duration: 9, ease: 'power2.inOut' }, 47)
        .to(phoneRig, { scale: 1.14, rotateY: -5, duration: 10, ease: 'power2.inOut' }, 56)
        .to(phoneRig, { scale: 0.86, rotateY: 0, duration: 8.5, ease: 'power2.inOut' }, 74)
        .to(phoneRig, { scale: 1.06, duration: 8.5, ease: 'power2.out' }, 82.5)
        .to(screenSettled, { opacity: 1, duration: 2 }, 88.5)
        .to(phoneRig, { scale: 0.88, opacity: 0.92, duration: 7.5 }, 92)
        .to([ambient, spotlight], { opacity: 0, duration: 6 }, 93);

      addMaskActChoreography(tl, acts[0], 14.5, 30, 1.02, false);
      addMaskActChoreography(tl, acts[1], 34.5, 52, 1.02, false);
      addMaskActChoreography(tl, acts[2], 56.5, 70, 1.02, false);
      addMaskActChoreography(tl, acts[3], 74.5, 88, 1.0, false);

      activeTrigger = tl.scrollTrigger ?? null;

      return () => {
        if (activeTrigger === tl.scrollTrigger) activeTrigger = null;
        tl.kill();
      };
    });

    // -----------------------------------------------------------------------
    // MOBILE (< 768px): Punchy zoom/tilt + backdrop words + guaranteed clearance
    // -----------------------------------------------------------------------
    mm.add('(max-width: 767px)', () => {
      sequence.syncTier();
      resetBaseState(0.76, 48, 10);

      const liftY = () => -Math.round(window.innerHeight * 0.09);

      const tl = gsap.timeline({
        defaults: { ease: 'none' },
        scrollTrigger: {
          trigger: section,
          pin: stage,
          pinSpacing: true,
          start: 'top top',
          end: () => `+=${Math.round(window.innerHeight * 4.5)}`,
          scrub: 0.4,
          anticipatePin: 1,
          invalidateOnRefresh: true,
          onUpdate: (self) => handleProgress(self.progress),
        },
      });

      tl.to({}, { duration: 100 }, 0);

      tl.to(scrollCue, { opacity: 0, y: 8, duration: 4.5 }, 0)
        .to(titleWrap, { scale: 1.85, y: -14, opacity: 0, duration: 11.5, ease: 'power2.in' }, 0.5)
        .to(ambient, { opacity: 0.72, scale: 0.96, duration: 10 }, 3.5)
        .to(spotlight, { opacity: 0.65, y: liftY, duration: 10 }, 4)
        .to(phoneRig, { opacity: 1, scale: 0.94, y: liftY, rotateX: 0, duration: 11, ease: 'power2.out' }, 3)
        .to(narrative, { opacity: 1, duration: 3.5 }, 13.5)
        .to(narrative, { opacity: 0, duration: 4 }, 92);

      tl.to(phoneRig, { scale: 1.04, rotateY: -4, duration: 8.5, ease: 'power2.inOut' }, 14)
        .to(phoneRig, { scale: 0.92, rotateY: 0, duration: 10.5, ease: 'power2.inOut' }, 22.5)
        .to(phoneRig, { scale: 1.05, rotateY: 5, duration: 10, ease: 'power2.inOut' }, 34)
        .to(phoneRig, { scale: 0.95, rotateY: 0, duration: 9, ease: 'power2.inOut' }, 47)
        .to(phoneRig, { scale: 1.05, rotateY: -5, duration: 10, ease: 'power2.inOut' }, 56)
        .to(phoneRig, { scale: 0.89, rotateY: 0, duration: 8.5, ease: 'power2.inOut' }, 74)
        .to(phoneRig, { scale: 1.03, duration: 8.5, ease: 'power2.out' }, 82.5)
        .to(screenSettled, { opacity: 1, duration: 2 }, 88.5)
        .to(phoneRig, { scale: 0.9, opacity: 0.92, duration: 7.5 }, 92)
        .to([ambient, spotlight], { opacity: 0, duration: 6 }, 93);

      addMaskActChoreography(tl, acts[0], 14.5, 30, 1.0, false);
      addMaskActChoreography(tl, acts[1], 34.5, 52, 1.0, false);
      addMaskActChoreography(tl, acts[2], 56.5, 70, 1.0, false);
      addMaskActChoreography(tl, acts[3], 74.5, 88, 1.0, false);

      activeTrigger = tl.scrollTrigger ?? null;

      return () => {
        if (activeTrigger === tl.scrollTrigger) activeTrigger = null;
        tl.kill();
      };
    });

    attachCinemaScrollLimiter(() => {
      if (
        !activeTrigger ||
        !Number.isFinite(activeTrigger.start) ||
        !Number.isFinite(activeTrigger.end) ||
        activeTrigger.end <= activeTrigger.start
      ) {
        return null;
      }
      return { start: activeTrigger.start, end: activeTrigger.end };
    });

    const refresh = () => {
      sequence.syncTier();
      ScrollTrigger.refresh();
    };
    if (document.readyState === 'complete') {
      window.requestAnimationFrame(refresh);
    } else {
      window.addEventListener('load', refresh, { once: true });
    }

    let orientTimer: number | undefined;
    let lastViewportWidth = window.innerWidth;
    const scheduleRefresh = (delay = 180) => {
      window.clearTimeout(orientTimer);
      orientTimer = window.setTimeout(refresh, delay);
    };

    window.addEventListener('orientationchange', () => scheduleRefresh(240));
    window.screen?.orientation?.addEventListener?.('change', () => scheduleRefresh(240));
    window.addEventListener(
      'resize',
      () => {
        if (window.innerWidth !== lastViewportWidth) {
          lastViewportWidth = window.innerWidth;
          scheduleRefresh(200);
        }
      },
      { passive: true }
    );
    window.addEventListener('pageshow', (e) => {
      if (e.persisted) window.requestAnimationFrame(refresh);
    });
  } catch {
    section.dataset.cinemaMode = 'static';
  }
}

initScrollCinema();
