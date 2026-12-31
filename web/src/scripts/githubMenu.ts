/**
 * Shared hover + click controller for desktop header dropdown menus
 * (Theme selector & GitHub menu) across main site and Starlight docs header.
 */
interface DropdownEntry {
  root: HTMLElement;
  close: () => void;
}

const activeDropdowns: DropdownEntry[] = [];

export function initGithubMenus(): void {
  const roots = document.querySelectorAll<HTMLElement>('[data-github-menu], [data-dropdown-menu]');

  for (const root of roots) {
    if (root.dataset.ghBound === 'true') continue;
    root.dataset.ghBound = 'true';

    const trigger = root.querySelector<HTMLButtonElement>('[data-github-trigger], [data-dropdown-trigger]');
    const popover = root.querySelector<HTMLElement>('[data-github-popover], [data-dropdown-popover]');
    if (!trigger || !popover) continue;

    let pinnedByClick = false;
    let closeTimer = 0;

    const clearCloseTimer = () => {
      if (closeTimer) {
        window.clearTimeout(closeTimer);
        closeTimer = 0;
      }
    };

    const closeSelf = () => {
      pinnedByClick = false;
      clearCloseTimer();
      root.dataset.open = 'false';
      trigger.setAttribute('aria-expanded', 'false');
      popover.setAttribute('aria-hidden', 'true');
    };

    const setOpen = (open: boolean) => {
      clearCloseTimer();
      if (open) {
        for (const entry of activeDropdowns) {
          if (entry.root !== root) entry.close();
        }
      }
      root.dataset.open = String(open);
      trigger.setAttribute('aria-expanded', String(open));
      popover.setAttribute('aria-hidden', String(!open));
    };

    activeDropdowns.push({ root, close: closeSelf });

    root.addEventListener('pointerenter', (e) => {
      if (e.pointerType === 'touch') return;
      clearCloseTimer();
      setOpen(true);
    });

    root.addEventListener('pointerleave', (e) => {
      if (e.pointerType === 'touch' || pinnedByClick) return;
      clearCloseTimer();
      closeTimer = window.setTimeout(() => {
        if (!pinnedByClick) setOpen(false);
      }, 130);
    });

    trigger.addEventListener('click', (e) => {
      e.stopPropagation();
      if (pinnedByClick) {
        pinnedByClick = false;
        setOpen(false);
      } else {
        pinnedByClick = true;
        setOpen(true);
      }
    });

    for (const item of popover.querySelectorAll('a, [role="menuitemradio"], [data-theme-choice]')) {
      item.addEventListener('click', () => {
        closeSelf();
      });
    }

    root.addEventListener('focusout', (e) => {
      const next = e.relatedTarget as Node | null;
      if (next && root.contains(next)) return;
      if (!pinnedByClick) setOpen(false);
    });

    document.addEventListener('click', (e) => {
      if (root.dataset.open !== 'true') return;
      if (!root.contains(e.target as Node)) {
        closeSelf();
      }
    });

    window.addEventListener('keydown', (e) => {
      if (e.key === 'Escape' && root.dataset.open === 'true') {
        closeSelf();
        trigger.focus({ preventScroll: true });
      }
    });
  }
}

initGithubMenus();
