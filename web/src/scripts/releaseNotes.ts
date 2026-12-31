export interface LocalChangelogPayload {
  intro: string;
  items: { title: string; body: string }[];
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${Math.round(bytes / 1024)} KB`;
}

// Safe DOM-only inline markdown renderer (bold, inline code, https links)
export function appendSafeInline(parent: Node, text: string): void {
  const tokenRe = /(\*\*[^*]+\*\*|`[^`]+`|\[[^\]]+\]\(https:\/\/[^)\s]+\))/g;
  let lastIdx = 0;
  let match: RegExpExecArray | null;
  while ((match = tokenRe.exec(text)) !== null) {
    if (match.index > lastIdx) {
      parent.appendChild(document.createTextNode(text.slice(lastIdx, match.index)));
    }
    const token = match[0];
    if (token.startsWith('**') && token.endsWith('**')) {
      const strong = document.createElement('strong');
      strong.className = 'font-semibold text-[var(--ink-primary)]';
      strong.textContent = token.slice(2, -2);
      parent.appendChild(strong);
    } else if (token.startsWith('`') && token.endsWith('`')) {
      const code = document.createElement('code');
      code.className =
        'rounded-md bg-[var(--bg-subtle)] border border-[var(--border-hairline)] px-1.5 py-0.5 font-mono text-[0.86em] text-[var(--ink-primary)] [overflow-wrap:anywhere]';
      code.textContent = token.slice(1, -1);
      parent.appendChild(code);
    } else {
      const linkMatch = token.match(/^\[([^\]]+)\]\((https:\/\/[^)\s]+)\)$/);
      if (linkMatch) {
        const a = document.createElement('a');
        a.href = linkMatch[2];
        a.target = '_blank';
        a.rel = 'noopener noreferrer';
        a.className = 'text-[var(--accent)] underline underline-offset-4 hover:opacity-80 [overflow-wrap:anywhere]';
        a.textContent = linkMatch[1];
        parent.appendChild(a);
      } else {
        parent.appendChild(document.createTextNode(token));
      }
    }
    lastIdx = match.index + token.length;
  }
  if (lastIdx < text.length) {
    parent.appendChild(document.createTextNode(text.slice(lastIdx)));
  }
}

export function renderSafeMarkdown(container: HTMLElement, markdown: string): void {
  const lines = markdown.replace(/\r\n/g, '\n').split('\n');
  const frag = document.createDocumentFragment();
  let listEl: HTMLUListElement | null = null;

  const flushList = () => {
    if (listEl) {
      frag.appendChild(listEl);
      listEl = null;
    }
  };

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) {
      flushList();
      continue;
    }
    const headingMatch = line.match(/^(#{1,4})\s+(.+)$/);
    if (headingMatch) {
      flushList();
      const h = document.createElement('h3');
      h.className = 'pt-2 text-[16px] font-semibold text-[var(--ink-primary)]';
      appendSafeInline(h, headingMatch[2].trim());
      frag.appendChild(h);
      continue;
    }
    const bulletMatch = line.match(/^[-*•]\s+(.+)$/);
    if (bulletMatch) {
      if (!listEl) {
        listEl = document.createElement('ul');
        listEl.className = 'space-y-2.5 pl-5 list-disc marker:text-[var(--ink-muted)]';
      }
      const li = document.createElement('li');
      appendSafeInline(li, bulletMatch[1].trim());
      listEl.appendChild(li);
      continue;
    }
    flushList();
    const p = document.createElement('p');
    appendSafeInline(p, line);
    frag.appendChild(p);
  }
  flushList();

  if (frag.childNodes.length > 0) {
    container.replaceChildren(frag);
  }
}

export function renderLocalEntry(
  container: HTMLElement,
  entry: LocalChangelogPayload,
  locale: 'zh-cn' | 'en'
): void {
  const frag = document.createDocumentFragment();
  if (entry.intro) {
    const p = document.createElement('p');
    appendSafeInline(p, entry.intro);
    frag.appendChild(p);
  }
  if (entry.items.length > 0) {
    const ul = document.createElement('ul');
    ul.className = 'space-y-2.5 pl-5 list-disc marker:text-[var(--ink-muted)]';
    const sep = locale === 'en' ? ': ' : '：';
    for (const item of entry.items) {
      const li = document.createElement('li');
      if (item.title) {
        const strong = document.createElement('strong');
        strong.className = 'font-semibold text-[var(--ink-primary)]';
        strong.textContent = `${item.title}${sep}`;
        li.appendChild(strong);
      }
      appendSafeInline(li, item.body);
      ul.appendChild(li);
    }
    frag.appendChild(ul);
  }
  if (frag.childNodes.length > 0) {
    container.replaceChildren(frag);
  }
}

export function isMostlyChinese(text: string): boolean {
  const stripped = text.replace(/`[^`\n]+`/g, '').replace(/https?:\/\/\S+/g, '');
  const cjk = (stripped.match(/[\u4e00-\u9fff]/g) ?? []).length;
  const latin = (stripped.match(/[A-Za-z]/g) ?? []).length;
  if (cjk >= 10) return true;
  return cjk + latin > 0 && cjk / (cjk + latin) >= 0.2;
}

export function extractLocalizedSection(markdown: string, locale: 'zh-cn' | 'en'): string | null {
  const normalized = markdown.replace(/\r\n/g, '\n');

  // 1. HTML comment markers: <!-- lang:en --> ... <!-- /lang:en --> or next <!-- lang:... -->
  const markerRe =
    locale === 'en'
      ? /<!--\s*lang:\s*en\s*-->([\s\S]*?)(?=<!--\s*(?:\/lang:\s*en|lang:\s*[a-z-]+)\s*-->|$)/i
      : /<!--\s*lang:\s*zh(?:-cn|-hans)?\s*-->([\s\S]*?)(?=<!--\s*(?:\/lang:\s*zh(?:-cn|-hans)?|lang:\s*[a-z-]+)\s*-->|$)/i;
  const markerMatch = normalized.match(markerRe);
  if (markerMatch && markerMatch[1].trim()) {
    return markerMatch[1].trim();
  }

  // 2. Bilingual headings: ## English / ## 中文 / ## 简体中文 / ### English / ...
  const lines = normalized.split('\n');
  const langHeadingRe = /^#{2,3}\s*(English|EN|中文|简体中文|ZH(?:-CN|-Hans)?)\s*$/i;
  const sections: { lang: 'en' | 'zh-cn'; lines: string[] }[] = [];
  let current: { lang: 'en' | 'zh-cn'; lines: string[] } | null = null;

  for (const line of lines) {
    const m = line.trim().match(langHeadingRe);
    if (m) {
      const lang: 'en' | 'zh-cn' = /^(english|en)$/i.test(m[1]) ? 'en' : 'zh-cn';
      current = { lang, lines: [] };
      sections.push(current);
      continue;
    }
    if (current) current.lines.push(line);
  }

  if (sections.length >= 2 || sections.some((s) => s.lang === locale)) {
    const target = sections.find((s) => s.lang === locale);
    if (target) {
      const text = target.lines.join('\n').trim();
      if (text) return text;
    }
  }

  return null;
}

export function readLocalChangelogsMap(root: HTMLElement): Record<string, LocalChangelogPayload> {
  const el = root.querySelector<HTMLScriptElement>('script[data-local-changelogs]');
  if (!el?.textContent) return {};
  try {
    const parsed = JSON.parse(el.textContent);
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch {
    return {};
  }
}

export function renderSmartReleaseBody(
  container: HTMLElement,
  opts: {
    liveBody: string;
    tag: string;
    locale: 'zh-cn' | 'en';
    localMap: Record<string, LocalChangelogPayload>;
    untranslatedNote: string;
  }
): void {
  const { liveBody, tag, locale, localMap, untranslatedNote } = opts;
  const localEntry = tag ? localMap[tag.trim().toLowerCase()] : undefined;

  if (liveBody) {
    const extracted = extractLocalizedSection(liveBody, locale);
    if (extracted) {
      renderSafeMarkdown(container, extracted);
      return;
    }

    const bodyIsZh = isMostlyChinese(liveBody);
    const mismatch = (locale === 'en' && bodyIsZh) || (locale === 'zh-cn' && !bodyIsZh);

    if (mismatch) {
      if (localEntry) {
        renderLocalEntry(container, localEntry, locale);
        return;
      }
      renderSafeMarkdown(container, liveBody);
      if (untranslatedNote) {
        const note = document.createElement('p');
        note.className = 'mb-3 text-[12.5px] text-[var(--ink-muted)]';
        note.textContent = untranslatedNote;
        container.prepend(note);
      }
      return;
    }

    renderSafeMarkdown(container, liveBody);
    return;
  }

  if (localEntry) {
    renderLocalEntry(container, localEntry, locale);
  }
}
