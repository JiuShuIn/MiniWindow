export interface CinemaScrollRange {
  start: number;
  end: number;
}

const NAV_KEYS = new Set([
  'ArrowUp',
  'ArrowDown',
  'PageUp',
  'PageDown',
  'Home',
  'End',
  ' ',
  'Spacebar',
]);

function isExcludedTarget(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) return false;
  return Boolean(
    target.closest(
      'header, [role="dialog"], [data-feature-carousel], a, button, input, select, textarea'
    )
  );
}

function getMaxDocScroll(): number {
  const doc = document.documentElement;
  return Math.max(0, doc.scrollHeight - (window.innerHeight || doc.clientHeight));
}

function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value));
}

const WHEEL_EXIT_OVERSHOOT = 160;
const TOUCH_EXIT_OVERSHOOT = 120;
const REVERSE_ENTRY_MARGIN = 12;

/**
 * Non-trapping scroll speed & inertia limiter scoped strictly to the pinned ScrollCinema range.
 * Caps touch fling momentum and desktop wheel bursts so a single swipe progresses ~1 act instead
 * of shooting straight to the bottom, while yielding seamlessly to native scroll at boundaries.
 */
export function attachCinemaScrollLimiter(
  getRange: () => CinemaScrollRange | null
): () => void {
  let rafId = 0;
  let mode: 'none' | 'touch-inertia' | 'wheel' = 'none';
  let prevProgrammaticFromY: number | null = null;
  let prevProgrammaticToY: number | null = null;
  let lastProgrammaticFromY: number | null = null;
  let lastProgrammaticToY: number | null = null;
  let virtualY = 0;
  let wheelVirtualY = 0;
  let stallFrames = 0;
  let lastObservedActualY = 0;

  // Touch gesture state
  let touchActive = false;
  let touchClaimed = false;
  let touchAxis: 'none' | 'vertical' | 'horizontal' = 'none';
  let touchStartX = 0;
  let touchStartY = 0;
  let lastTouchY = 0;
  let lastTouchTime = 0;
  let touchVelocity = 0; // px / ms in scrollY direction (+ = scroll down)

  // Inertia glide state
  let inertiaVelocity = 0; // px / ms
  let inertiaRemaining = 0; // px
  let lastFrameTime = 0;

  // Desktop wheel queue state
  let wheelTargetY = 0;

  const stopMotion = () => {
    if (rafId) {
      window.cancelAnimationFrame(rafId);
      rafId = 0;
    }
    mode = 'none';
    inertiaVelocity = 0;
    inertiaRemaining = 0;
    lastFrameTime = 0;
    stallFrames = 0;
    prevProgrammaticFromY = null;
    prevProgrammaticToY = null;
    lastProgrammaticFromY = null;
    lastProgrammaticToY = null;
  };

  const resetTouchState = () => {
    touchActive = false;
    touchClaimed = false;
    touchAxis = 'none';
    touchVelocity = 0;
  };

  const applyScroll = (rawY: number, minY: number, maxY: number): number => {
    const beforeY = window.scrollY;
    const nextY = clamp(rawY, minY, Math.max(minY, maxY));
    prevProgrammaticFromY = lastProgrammaticFromY;
    prevProgrammaticToY = lastProgrammaticToY;
    lastProgrammaticFromY = beforeY;
    lastProgrammaticToY = nextY;
    window.scrollTo(0, nextY);
    return nextY;
  };

  const stepTouchInertia = (now: number) => {
    if (mode !== 'touch-inertia') return;
    const range = getRange();
    if (!range || document.body.classList.contains('mw-sidebar-open')) {
      stopMotion();
      return;
    }

    const dt = lastFrameTime ? Math.min(34, Math.max(1, now - lastFrameTime)) : 16.67;
    lastFrameTime = now;

    const maxDocY = getMaxDocScroll();
    const maxY = Math.min(maxDocY, Math.max(virtualY, range.end + TOUCH_EXIT_OVERSHOOT));

    if (
      Math.abs(inertiaVelocity) < 0.02 ||
      inertiaRemaining <= 0.5 ||
      (inertiaVelocity > 0 && virtualY >= maxY - 0.5) ||
      (inertiaVelocity < 0 && virtualY <= range.start + 0.5)
    ) {
      stopMotion();
      return;
    }

    let delta = inertiaVelocity * dt;
    if (Math.abs(delta) > inertiaRemaining) {
      delta = Math.sign(delta) * inertiaRemaining;
    }

    const prevY = virtualY;
    virtualY = applyScroll(prevY + delta, range.start, maxY);
    const moved = Math.abs(virtualY - prevY);
    inertiaRemaining = Math.max(0, inertiaRemaining - moved);
    inertiaVelocity *= Math.pow(0.935, dt / 16.67);

    const actualAfter = window.scrollY;
    if (Math.abs(actualAfter - lastObservedActualY) >= 0.05) {
      lastObservedActualY = actualAfter;
      stallFrames = 0;
    } else if (Math.abs(virtualY - actualAfter) > 2.5) {
      stallFrames += 1;
      if (stallFrames >= 4) {
        stopMotion();
        return;
      }
    }

    if (moved < 0.25 && Math.abs(delta) > 0.5) {
      stopMotion();
      return;
    }

    rafId = window.requestAnimationFrame(stepTouchInertia);
  };

  const stepWheel = (now: number) => {
    if (mode !== 'wheel') return;
    const range = getRange();
    if (!range || document.body.classList.contains('mw-sidebar-open')) {
      stopMotion();
      return;
    }

    const vh = Math.max(320, window.innerHeight || document.documentElement.clientHeight);
    const dt = lastFrameTime ? Math.min(34, Math.max(1, now - lastFrameTime)) : 16.67;
    lastFrameTime = now;

    const minY = range.start;
    const maxDocY = getMaxDocScroll();
    wheelTargetY = clamp(wheelTargetY, minY, Math.max(minY, maxDocY));

    const diff = wheelTargetY - wheelVirtualY;
    if (Math.abs(diff) <= 1.25) {
      const finalY =
        diff > 0
          ? Math.min(maxDocY, Math.ceil(wheelTargetY))
          : diff < 0
            ? Math.max(minY, Math.floor(wheelTargetY))
            : wheelTargetY;
      applyScroll(finalY, minY, maxDocY);
      stopMotion();
      return;
    }

    const maxSpeedPxPerMs = (vh * 1.45) / 1000;
    const maxStep = Math.max(1.5, maxSpeedPxPerMs * dt);
    const eased = diff * Math.min(1, dt / 68);
    const minStep = Math.min(Math.abs(diff), 1.25);
    const rawStep = Math.abs(eased) < minStep ? Math.sign(diff) * minStep : eased;
    const step = clamp(rawStep, -maxStep, maxStep);
    wheelVirtualY = clamp(wheelVirtualY + step, minY, Math.max(minY, maxDocY));
    applyScroll(wheelVirtualY, minY, maxDocY);

    const actualAfter = window.scrollY;
    if (Math.abs(actualAfter - lastObservedActualY) >= 0.05) {
      lastObservedActualY = actualAfter;
      stallFrames = 0;
    } else if (Math.abs(wheelVirtualY - actualAfter) > 2.5) {
      stallFrames += 1;
      if (stallFrames >= 4) {
        stopMotion();
        return;
      }
    }

    rafId = window.requestAnimationFrame(stepWheel);
  };

  const onTouchStart = (e: TouchEvent) => {
    stopMotion();
    resetTouchState();

    if (e.touches.length !== 1) return;
    if (document.body.classList.contains('mw-sidebar-open')) return;
    if (isExcludedTarget(e.target)) return;

    const range = getRange();
    if (!range) return;

    const t = e.touches[0];
    touchActive = true;
    touchStartX = t.clientX;
    touchStartY = t.clientY;
    lastTouchY = t.clientY;
    lastTouchTime = performance.now();
  };

  const onTouchMove = (e: TouchEvent) => {
    if (!touchActive) return;
    if (e.touches.length !== 1 || document.body.classList.contains('mw-sidebar-open')) {
      resetTouchState();
      return;
    }

    const range = getRange();
    if (!range) {
      resetTouchState();
      return;
    }

    const t = e.touches[0];
    const now = performance.now();
    const totalDx = t.clientX - touchStartX;
    const totalDy = t.clientY - touchStartY;

    if (touchAxis === 'none') {
      if (Math.max(Math.abs(totalDx), Math.abs(totalDy)) < 3) return;
      if (Math.abs(totalDx) > Math.abs(totalDy) * 1.35) {
        touchAxis = 'horizontal';
        touchActive = false;
        return;
      }
      touchAxis = 'vertical';
    }

    // deltaScroll > 0 means finger moves up (scrolling downward toward content)
    const rawDeltaScroll = lastTouchY - t.clientY;
    const dt = Math.max(1, now - lastTouchTime);
    const currentY = window.scrollY;

    if (!touchClaimed) {
      if (rawDeltaScroll === 0) return;
      // Yield to native pull-to-refresh at very top
      if (currentY <= range.start + 1 && rawDeltaScroll < 0) {
        touchActive = false;
        return;
      }
      // Yield to native scroll past cinema bottom
      if (currentY >= range.end - 1 && rawDeltaScroll > 0) {
        touchActive = false;
        return;
      }
      // Yield to native upward scroll while still well below cinema
      if (currentY > range.end + REVERSE_ENTRY_MARGIN) {
        touchActive = false;
        return;
      }
      if (!e.cancelable) {
        resetTouchState();
        return;
      }
      touchClaimed = true;
      virtualY = currentY;
    }

    if (e.cancelable) e.preventDefault();

    if (Math.abs(window.scrollY - virtualY) > 16) {
      virtualY = window.scrollY;
    }

    const vh = Math.max(320, window.innerHeight || document.documentElement.clientHeight);
    const maxStep = Math.max(32, dt * vh * 0.0042);
    const clampedDelta = clamp(rawDeltaScroll, -maxStep, maxStep);
    virtualY = applyScroll(virtualY + clampedDelta, range.start, getMaxDocScroll());

    const instantVel = clampedDelta / dt;
    touchVelocity = touchVelocity === 0 ? instantVel : touchVelocity * 0.4 + instantVel * 0.6;
    lastTouchY = t.clientY;
    lastTouchTime = now;
  };

  const onTouchEnd = () => {
    const wasClaimed = touchClaimed;
    const elapsedSinceMove = performance.now() - lastTouchTime;
    const rawVel = elapsedSinceMove > 90 ? 0 : touchVelocity;

    resetTouchState();

    if (!wasClaimed) return;
    const range = getRange();
    if (!range) return;

    const currentY = window.scrollY;
    const maxDocY = getMaxDocScroll();
    const maxInertiaY = Math.min(maxDocY, range.end + TOUCH_EXIT_OVERSHOOT);
    if ((rawVel > 0 && currentY >= maxInertiaY - 1) || (rawVel < 0 && currentY <= range.start + 1)) {
      return;
    }

    const vh = Math.max(320, window.innerHeight || document.documentElement.clientHeight);
    const maxVelPxPerMs = (vh * 1.45) / 1000;
    const clampedVel = clamp(rawVel, -maxVelPxPerMs, maxVelPxPerMs);

    if (Math.abs(clampedVel) < 0.08) return;

    mode = 'touch-inertia';
    virtualY = Math.max(range.start, currentY);
    lastObservedActualY = currentY;
    stallFrames = 0;
    inertiaVelocity = clampedVel;
    inertiaRemaining = vh * 0.55;
    lastFrameTime = 0;
    rafId = window.requestAnimationFrame(stepTouchInertia);
  };

  const onTouchCancel = () => {
    resetTouchState();
    stopMotion();
  };

  const onWheel = (e: WheelEvent) => {
    if (e.ctrlKey || e.metaKey) return;
    if (Math.abs(e.deltaY) < Math.abs(e.deltaX) || e.deltaY === 0) return;
    if (document.body.classList.contains('mw-sidebar-open')) return;
    if (isExcludedTarget(e.target)) return;

    const range = getRange();
    if (!range) return;

    const currentY = window.scrollY;
    const vh = Math.max(320, window.innerHeight || document.documentElement.clientHeight);

    let normalizedDelta = e.deltaY;
    if (e.deltaMode === 1) normalizedDelta *= 36;
    else if (e.deltaMode === 2) normalizedDelta *= vh;

    // Yield to native scroll outside active ScrollCinema boundaries in current direction
    if (currentY <= range.start + 1 && normalizedDelta < 0) {
      stopMotion();
      return;
    }
    if (currentY >= range.end - 1 && normalizedDelta > 0) {
      stopMotion();
      return;
    }
    if (currentY > range.end + REVERSE_ENTRY_MARGIN) {
      stopMotion();
      return;
    }

    if (e.cancelable) e.preventDefault();

    const clampedEventDelta = clamp(normalizedDelta, -150, 150);
    if (mode === 'touch-inertia') {
      stopMotion();
    }

    const reversed = mode === 'wheel' && (wheelTargetY - currentY) * clampedEventDelta < 0;
    const baseY = mode === 'wheel' && !reversed ? wheelTargetY : Math.max(range.start, currentY);
    if (mode !== 'wheel' || reversed) {
      wheelVirtualY = Math.max(range.start, currentY);
      lastObservedActualY = currentY;
      stallFrames = 0;
    }

    const maxDocY = getMaxDocScroll();
    const maxWheelY = Math.min(
      maxDocY,
      Math.max(baseY, range.end + Math.max(WHEEL_EXIT_OVERSHOOT, Math.abs(clampedEventDelta)))
    );
    const maxLead = vh * 0.7;

    wheelTargetY = clamp(
      clamp(baseY + clampedEventDelta, currentY - maxLead, currentY + maxLead),
      range.start,
      Math.max(range.start, maxWheelY)
    );

    if (mode !== 'wheel') {
      mode = 'wheel';
      lastFrameTime = 0;
      rafId = window.requestAnimationFrame(stepWheel);
    }
  };

  const onScroll = () => {
    if (mode === 'none' || lastProgrammaticToY === null) return;
    const y = window.scrollY;
    const minExpected = Math.min(
      lastProgrammaticFromY ?? lastProgrammaticToY,
      lastProgrammaticToY,
      prevProgrammaticFromY ?? lastProgrammaticToY,
      prevProgrammaticToY ?? lastProgrammaticToY
    );
    const maxExpected = Math.max(
      lastProgrammaticFromY ?? lastProgrammaticToY,
      lastProgrammaticToY,
      prevProgrammaticFromY ?? lastProgrammaticToY,
      prevProgrammaticToY ?? lastProgrammaticToY
    );
    if (y < minExpected - 16 || y > maxExpected + 16) {
      stopMotion();
    }
  };

  const onKeyDown = (e: KeyboardEvent) => {
    if (NAV_KEYS.has(e.key)) stopMotion();
  };

  const onPointerDown = (e: PointerEvent) => {
    if (e.pointerType === 'mouse') stopMotion();
  };

  const onVisibilityChange = () => {
    if (document.hidden) stopMotion();
  };

  const onBlurOrPageShow = () => {
    resetTouchState();
    stopMotion();
  };

  window.addEventListener('touchstart', onTouchStart, { passive: true });
  window.addEventListener('touchmove', onTouchMove, { passive: false });
  window.addEventListener('touchend', onTouchEnd, { passive: true });
  window.addEventListener('touchcancel', onTouchCancel, { passive: true });
  window.addEventListener('wheel', onWheel, { passive: false });
  window.addEventListener('scroll', onScroll, { passive: true });
  window.addEventListener('keydown', onKeyDown, { passive: true });
  window.addEventListener('pointerdown', onPointerDown, { passive: true });
  window.addEventListener('blur', onBlurOrPageShow);
  window.addEventListener('pageshow', onBlurOrPageShow);
  document.addEventListener('visibilitychange', onVisibilityChange);

  return () => {
    resetTouchState();
    stopMotion();
    window.removeEventListener('touchstart', onTouchStart);
    window.removeEventListener('touchmove', onTouchMove);
    window.removeEventListener('touchend', onTouchEnd);
    window.removeEventListener('touchcancel', onTouchCancel);
    window.removeEventListener('wheel', onWheel);
    window.removeEventListener('scroll', onScroll);
    window.removeEventListener('keydown', onKeyDown);
    window.removeEventListener('pointerdown', onPointerDown);
    window.removeEventListener('blur', onBlurOrPageShow);
    window.removeEventListener('pageshow', onBlurOrPageShow);
    document.removeEventListener('visibilitychange', onVisibilityChange);
  };
}
