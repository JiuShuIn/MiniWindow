import fs from 'node:fs';
import path from 'node:path';
import { FALLBACK_VERSION, LATEST_RELEASE_API, RELEASES_LIST_API, RELEASES_URL } from './project';
import type { Locale } from '../i18n/types';

export type InlineSegment =
  | { type: 'text' | 'strong' | 'code'; value: string }
  | { type: 'link'; value: string; href: string };

export interface AppUpdateItem {
  title: string;
  body: string;
  segments: InlineSegment[];
}

export interface LatestReleaseFallback {
  version: string;
  intro: string;
  items: AppUpdateItem[];
}

export interface LocalChangelogPayload {
  intro: string;
  items: { title: string; body: string }[];
}

export interface BuildReleaseView {
  version: string;
  releaseUrl: string;
  publishedAt: string;
  isLatest: boolean;
  isPrerelease: boolean;
  apkUrl: string;
  apkName: string;
  apkSizeLabel: string;
  sourceUrl: string;
  sourceSizeLabel: string;
  intro: string;
  items: AppUpdateItem[];
  notice: string;
  fromLiveApi: boolean;
}

interface GitHubAssetRaw {
  name?: unknown;
  browser_download_url?: unknown;
  size?: unknown;
}

interface GitHubReleaseRaw {
  tag_name?: unknown;
  name?: unknown;
  html_url?: unknown;
  published_at?: unknown;
  body?: unknown;
  draft?: unknown;
  prerelease?: unknown;
  assets?: unknown;
}

export function isSafeGithubUrl(url: unknown): url is string {
  return typeof url === 'string' && url.startsWith('https://github.com/');
}

function formatBytesBuild(bytes: unknown): string {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${Math.round(bytes / 1024)} KB`;
}

export function parseInlineSegments(text: string): InlineSegment[] {
  const segments: InlineSegment[] = [];
  const tokenRe = /(\*\*[^*]+\*\*|`[^`]+`|\[[^\]]+\]\(https:\/\/[^)\s]+\))/g;
  let lastIdx = 0;
  let match: RegExpExecArray | null;

  while ((match = tokenRe.exec(text)) !== null) {
    if (match.index > lastIdx) {
      segments.push({ type: 'text', value: text.slice(lastIdx, match.index) });
    }
    const token = match[0];
    if (token.startsWith('**') && token.endsWith('**')) {
      segments.push({ type: 'strong', value: token.slice(2, -2) });
    } else if (token.startsWith('`') && token.endsWith('`')) {
      segments.push({ type: 'code', value: token.slice(1, -1) });
    } else {
      const linkMatch = token.match(/^\[([^\]]+)\]\((https:\/\/[^)\s]+)\)$/);
      if (linkMatch) {
        segments.push({ type: 'link', value: linkMatch[1], href: linkMatch[2] });
      } else {
        segments.push({ type: 'text', value: token });
      }
    }
    lastIdx = match.index + token.length;
  }

  if (lastIdx < text.length) {
    segments.push({ type: 'text', value: text.slice(lastIdx) });
  }
  return segments;
}

function parseMarkdownEntry(rawBody: string): { intro: string; items: AppUpdateItem[] } {
  const lines = rawBody.replace(/\r\n/g, '\n').split('\n');
  let intro = '';
  const items: AppUpdateItem[] = [];

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || /^#{1,4}\s+/.test(line)) continue;
    const bulletMatch = line.match(/^[-*•]\s+(.+)$/);
    if (bulletMatch) {
      const content = bulletMatch[1].trim();
      const boldMatch = content.match(/^\*\*(.+?)\*\*[：:]\s*(.+)$/);
      if (boldMatch) {
        const body = boldMatch[2].trim();
        items.push({
          title: boldMatch[1].trim(),
          body,
          segments: parseInlineSegments(body),
        });
      } else {
        items.push({
          title: '',
          body: content,
          segments: parseInlineSegments(content),
        });
      }
    } else if (!intro) {
      intro = line;
    }
  }
  return { intro, items };
}

function isMostlyChineseBuild(text: string): boolean {
  const stripped = text.replace(/`[^`\n]+`/g, '').replace(/https?:\/\/\S+/g, '');
  const cjk = (stripped.match(/[\u4e00-\u9fff]/g) ?? []).length;
  const latin = (stripped.match(/[A-Za-z]/g) ?? []).length;
  if (cjk >= 10) return true;
  return cjk + latin > 0 && cjk / (cjk + latin) >= 0.2;
}

function extractLocalizedSectionBuild(markdown: string, locale: Locale): string | null {
  const normalized = markdown.replace(/\r\n/g, '\n');
  const markerRe =
    locale === 'en'
      ? /<!--\s*lang:\s*en\s*-->([\s\S]*?)(?=<!--\s*(?:\/lang:\s*en|lang:\s*[a-z-]+)\s*-->|$)/i
      : /<!--\s*lang:\s*zh(?:-cn|-hans)?\s*-->([\s\S]*?)(?=<!--\s*(?:\/lang:\s*zh(?:-cn|-hans)?|lang:\s*[a-z-]+)\s*-->|$)/i;
  const markerMatch = normalized.match(markerRe);
  if (markerMatch && markerMatch[1].trim()) {
    return markerMatch[1].trim();
  }

  const lines = normalized.split('\n');
  const langHeadingRe = /^#{2,3}\s*(English|EN|中文|简体中文|ZH(?:-CN|-Hans)?)\s*$/i;
  const sections: { lang: Locale; lines: string[] }[] = [];
  let current: { lang: Locale; lines: string[] } | null = null;

  for (const line of lines) {
    const m = line.trim().match(langHeadingRe);
    if (m) {
      const lang: Locale = /^(english|en)$/i.test(m[1]) ? 'en' : 'zh-cn';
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

export function loadAllReleasesFallback(locale: Locale = 'zh-cn'): LatestReleaseFallback[] {
  const candidates =
    locale === 'en'
      ? [
          path.resolve(process.cwd(), '../docx/changelog.en.md'),
          path.resolve(process.cwd(), 'docx/changelog.en.md'),
          path.resolve(process.cwd(), '../docx/changelog.md'),
          path.resolve(process.cwd(), 'docx/changelog.md'),
        ]
      : [
          path.resolve(process.cwd(), '../docx/changelog.md'),
          path.resolve(process.cwd(), 'docx/changelog.md'),
        ];
  const filePath = candidates.find((p) => fs.existsSync(p));
  if (!filePath) {
    return [{ version: FALLBACK_VERSION, intro: '', items: [] }];
  }

  const raw = fs.readFileSync(filePath, 'utf8').replace(/\r\n/g, '\n');
  const lines = raw.split('\n');
  const releases: LatestReleaseFallback[] = [];
  let current: { version: string; bodyLines: string[] } | null = null;

  for (const rawLine of lines) {
    const headingMatch = rawLine.trim().match(/^##\s+(.+)$/);
    if (headingMatch) {
      if (current) {
        const parsed = parseMarkdownEntry(current.bodyLines.join('\n'));
        releases.push({ version: current.version, intro: parsed.intro, items: parsed.items });
      }
      current = { version: headingMatch[1].trim(), bodyLines: [] };
      continue;
    }
    if (current) current.bodyLines.push(rawLine);
  }
  if (current) {
    const parsed = parseMarkdownEntry(current.bodyLines.join('\n'));
    releases.push({ version: current.version, intro: parsed.intro, items: parsed.items });
  }

  return releases.length > 0 ? releases : [{ version: FALLBACK_VERSION, intro: '', items: [] }];
}

export function buildLocalChangelogsMap(
  releases: LatestReleaseFallback[]
): Record<string, LocalChangelogPayload> {
  const map: Record<string, LocalChangelogPayload> = {};
  for (const rel of releases) {
    const key = rel.version.trim().toLowerCase();
    if (!key) continue;
    map[key] = {
      intro: rel.intro,
      items: rel.items.map(({ title, body }) => ({ title, body })),
    };
  }
  return map;
}

let cachedLatestPromise: Promise<GitHubReleaseRaw | null> | null = null;
let cachedListPromise: Promise<GitHubReleaseRaw[] | null> | null = null;

async function fetchJsonWithTimeout<T>(url: string, timeoutMs = 3000): Promise<T | null> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      headers: {
        Accept: 'application/vnd.github+json',
        'User-Agent': 'MiniWindow-Web-Build',
      },
      signal: controller.signal,
    });
    if (!res.ok) return null;
    return (await res.json()) as T;
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

function getBuildLatestRaw(): Promise<GitHubReleaseRaw | null> {
  if (!cachedLatestPromise) {
    cachedLatestPromise = fetchJsonWithTimeout<GitHubReleaseRaw>(LATEST_RELEASE_API, 3000);
  }
  return cachedLatestPromise;
}

function getBuildListRaw(): Promise<GitHubReleaseRaw[] | null> {
  if (!cachedListPromise) {
    cachedListPromise = fetchJsonWithTimeout<GitHubReleaseRaw[]>(RELEASES_LIST_API, 3000);
  }
  return cachedListPromise;
}

function toBuildReleaseView(
  raw: GitHubReleaseRaw,
  locale: Locale,
  localEntries: LatestReleaseFallback[],
  untranslatedNote: string,
  isLatest: boolean
): BuildReleaseView | null {
  const tag =
    typeof raw.tag_name === 'string' && raw.tag_name.trim()
      ? raw.tag_name.trim()
      : typeof raw.name === 'string' && raw.name.trim()
        ? raw.name.trim()
        : '';
  if (!tag) return null;

  const releaseUrl = isSafeGithubUrl(raw.html_url)
    ? raw.html_url
    : `${RELEASES_URL}/tag/${encodeURIComponent(tag)}`;

  const assets = Array.isArray(raw.assets) ? (raw.assets as GitHubAssetRaw[]) : [];
  const apk = assets.find(
    (a) =>
      typeof a?.name === 'string' &&
      a.name.toLowerCase().endsWith('.apk') &&
      isSafeGithubUrl(a.browser_download_url)
  );
  const sourceZip = assets.find(
    (a) =>
      typeof a?.name === 'string' &&
      a.name.toLowerCase().endsWith('-source.zip') &&
      isSafeGithubUrl(a.browser_download_url)
  );

  const localEntry = localEntries.find((e) => e.version.trim().toLowerCase() === tag.toLowerCase());
  const liveBody = typeof raw.body === 'string' ? raw.body.trim() : '';

  let intro = '';
  let items: AppUpdateItem[] = [];
  let notice = '';

  if (liveBody) {
    const extracted = extractLocalizedSectionBuild(liveBody, locale);
    if (extracted) {
      const parsed = parseMarkdownEntry(extracted);
      intro = parsed.intro;
      items = parsed.items;
    } else {
      const bodyIsZh = isMostlyChineseBuild(liveBody);
      const mismatch = (locale === 'en' && bodyIsZh) || (locale === 'zh-cn' && !bodyIsZh);
      if (mismatch && localEntry) {
        intro = localEntry.intro;
        items = localEntry.items;
      } else {
        const parsed = parseMarkdownEntry(liveBody);
        intro = parsed.intro;
        items = parsed.items;
        if (mismatch) notice = untranslatedNote;
      }
    }
  } else if (localEntry) {
    intro = localEntry.intro;
    items = localEntry.items;
  }

  return {
    version: tag,
    releaseUrl,
    publishedAt: typeof raw.published_at === 'string' ? raw.published_at : '',
    isLatest,
    isPrerelease: Boolean(raw.prerelease),
    apkUrl: apk && isSafeGithubUrl(apk.browser_download_url) ? apk.browser_download_url : releaseUrl,
    apkName: apk && typeof apk.name === 'string' ? apk.name : '',
    apkSizeLabel: apk ? formatBytesBuild(apk.size) : '',
    sourceUrl:
      sourceZip && isSafeGithubUrl(sourceZip.browser_download_url)
        ? sourceZip.browser_download_url
        : '',
    sourceSizeLabel: sourceZip ? formatBytesBuild(sourceZip.size) : '',
    intro,
    items,
    notice,
    fromLiveApi: true,
  };
}

function getBaselineFallbackView(
  localEntries: LatestReleaseFallback[]
): BuildReleaseView {
  const baseline =
    localEntries.find((e) => e.version.trim().toLowerCase() === FALLBACK_VERSION.toLowerCase()) ??
    localEntries[localEntries.length - 1] ??
    { version: FALLBACK_VERSION, intro: '', items: [] };
  const version = baseline.version.trim().toLowerCase() === FALLBACK_VERSION.toLowerCase()
    ? FALLBACK_VERSION
    : baseline.version;

  return {
    version,
    releaseUrl: `${RELEASES_URL}/latest`,
    publishedAt: '',
    isLatest: true,
    isPrerelease: false,
    apkUrl: `${RELEASES_URL}/latest`,
    apkName: '',
    apkSizeLabel: '',
    sourceUrl: '',
    sourceSizeLabel: '',
    intro: baseline.intro,
    items: baseline.items,
    notice: '',
    fromLiveApi: false,
  };
}

export async function resolveBuildLatestRelease(
  locale: Locale,
  untranslatedNote = ''
): Promise<BuildReleaseView> {
  const localEntries = loadAllReleasesFallback(locale);
  const raw = await getBuildLatestRaw();
  if (raw && typeof raw === 'object' && !raw.draft) {
    const view = toBuildReleaseView(raw, locale, localEntries, untranslatedNote, true);
    if (view) return view;
  }
  return getBaselineFallbackView(localEntries);
}

export async function resolveBuildReleasesList(
  locale: Locale,
  untranslatedNote = ''
): Promise<BuildReleaseView[]> {
  const localEntries = loadAllReleasesFallback(locale);
  const rawList = await getBuildListRaw();
  if (Array.isArray(rawList)) {
    const published = rawList.filter((r) => r && typeof r === 'object' && !r.draft);
    const firstStableIdx = published.findIndex((r) => !r.prerelease);
    const mapped = published
      .map((rel, idx) =>
        toBuildReleaseView(rel, locale, localEntries, untranslatedNote, idx === firstStableIdx)
      )
      .filter((v): v is BuildReleaseView => v !== null);
    if (mapped.length > 0) return mapped;
  }
  const fallback = getBaselineFallbackView(localEntries);
  return [{ ...fallback, releaseUrl: `${RELEASES_URL}/tag/${encodeURIComponent(fallback.version)}` }];
}
