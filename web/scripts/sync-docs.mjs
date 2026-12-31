import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import sharp from 'sharp';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const WEB_ROOT = path.resolve(__dirname, '..');
const REPO_ROOT = path.resolve(WEB_ROOT, '..');

const OUT_DOCS_DIR = path.join(WEB_ROOT, 'src', 'content', 'docs');
const OUT_MEDIA_DIR = path.join(WEB_ROOT, 'public', 'docs-media');
const OUT_SIDEBAR_FILE = path.join(WEB_ROOT, 'src', 'generated', 'docs-sidebar.json');
const GITHUB_BASE = 'https://github.com/JiuShuIn/MiniWindow';

const USAGE_ANCHOR_ROUTES = {
  setup: '/docs/install/',
  tile: '/docs/launch/',
  sidebar: '/docs/launch/',
  swipe: '/docs/launch/',
  notification: '/docs/launch/',
  controls: '/docs/windows/',
  dock: '/docs/windows/',
  settings: '/docs/windows/',
};

// Curated sidebar groups & ordering; unknown auto-discovered docs default to group "more".
const SIDEBAR_GROUPS = [
  { key: 'getting-started', label: '快速开始', enLabel: 'Getting Started' },
  { key: 'features', label: '功能介绍与使用', enLabel: 'Features & Usage' },
  { key: 'compatibility', label: '兼容性与排查', enLabel: 'Compatibility & FAQ' },
  { key: 'releases', label: '版本记录', enLabel: 'Releases' },
  { key: 'developer', label: '开发者文档', enLabel: 'Developer' },
  { key: 'more', label: '更多文档', enLabel: 'More Docs' },
];

const BUILTIN_DOC_META = {
  faq: {
    group: 'compatibility',
    order: 2,
    zh: {
      title: '常见问题',
      description: '重启提示、未激活排查、侧边栏/磁贴无响应、通知小窗与重启验证顺序。',
    },
    en: {
      title: 'FAQ',
      description: 'Troubleshooting activation, reboots, sidebar/tile responses, notifications, and post-reboot checks.',
    },
  },
  changelog: {
    group: 'releases',
    order: 1,
    zh: {
      title: '应用升级日志',
      description: 'MiniWindow 正式版本更新内容记录。',
    },
    en: {
      title: 'Release Notes',
      description: 'Highlights for formal MiniWindow releases.',
    },
  },
  'build-log': {
    group: 'releases',
    order: 2,
    zh: {
      title: '测试构建日志',
      description: '按构建号记录日常测试构建、代码变更与测试补充。',
    },
    en: {
      title: 'Build Log',
      description: 'Build-by-build code changes, interface adjustments, and added tests.',
    },
  },
  'open-api': {
    group: 'developer',
    order: 1,
    zh: {
      title: '开放接口',
      description: '第三方 Android 应用调用 MiniWindow 选择器与开窗广播的协议说明和 Kotlin 封装。',
    },
    en: {
      title: 'Open API',
      description: 'Intent and broadcast integration guide and Kotlin helper for launching MiniWindow from Android apps.',
    },
  },
  development: {
    group: 'developer',
    order: 2,
    zh: {
      title: '构建与开发',
      description: 'MiniWindow 工程构建命令、真机隔离测试、仓库架构与发布许可说明。',
    },
    en: {
      title: 'Build & Development',
      description: 'Gradle build commands, isolated device tests, architecture map, and licensing checks.',
    },
  },
};

const CORE_SLUGS = new Set(['usage', 'index', 'install', 'launch', 'windows', 'compatibility']);

// Rebuilt dynamically on every syncDocs() run from README*, docx/usage*, and all discovered docx/*.md files.
let DOC_SOURCE_MAP = {};
const MEDIA_SRC_MAP = new Map();

function normalizePosix(p) {
  return path.posix.normalize(p.replaceAll('\\', '/')).replace(/^\.\//, '');
}

function escapeAttr(str) {
  return str
    .replaceAll('&', '&amp;')
    .replaceAll('"', '&quot;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;');
}

function stripTags(html) {
  return html.replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
}

function formatCaption(raw) {
  return raw
    .replace(/<\/?sub>/gi, '')
    .replace(/<\/?b>/gi, (m) => (m.startsWith('</') ? '</strong>' : '<strong>'))
    .replace(/<br\s*\/?>/gi, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

async function exists(p) {
  try {
    await fs.access(p);
    return true;
  } catch {
    return false;
  }
}

async function collectFilesRecursive(dir, { skipMedia = false } = {}) {
  const results = [];
  if (!(await exists(dir))) return results;
  const entries = await fs.readdir(dir, { withFileTypes: true });
  for (const entry of entries) {
    if (entry.name.startsWith('.') || entry.name.startsWith('_')) continue;
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (skipMedia && entry.name.toLowerCase() === 'media' && dir === path.join(REPO_ROOT, 'docx')) {
        continue;
      }
      results.push(...(await collectFilesRecursive(full, { skipMedia })));
    } else if (entry.isFile()) {
      results.push(full);
    }
  }
  return results;
}

async function pruneEmptyDirs(dir, keepRoot = true) {
  if (!(await exists(dir))) return;
  const entries = await fs.readdir(dir, { withFileTypes: true });
  for (const entry of entries) {
    if (entry.isDirectory()) {
      await pruneEmptyDirs(path.join(dir, entry.name), false);
    }
  }
  if (!keepRoot) {
    const remaining = await fs.readdir(dir);
    if (remaining.length === 0) await fs.rmdir(dir);
  }
}

async function syncMedia(quiet = false) {
  const mediaSrcRoot = path.join(REPO_ROOT, 'docx', 'media');
  await fs.mkdir(OUT_MEDIA_DIR, { recursive: true });

  const expectedOutFiles = new Set();
  MEDIA_SRC_MAP.clear();
  let optimized = 0;
  let copied = 0;

  const files = await collectFilesRecursive(mediaSrcRoot);
  for (const srcPath of files) {
    const ext = path.extname(srcPath).toLowerCase();
    if (!['.png', '.jpg', '.jpeg', '.webp', '.gif', '.svg'].includes(ext)) continue;

    const relFromMedia = normalizePosix(path.relative(mediaSrcRoot, srcPath));
    const relDir = path.posix.dirname(relFromMedia);
    const baseName = path.posix.basename(relFromMedia, ext);
    const outDir = relDir === '.' ? OUT_MEDIA_DIR : path.join(OUT_MEDIA_DIR, relDir);
    await fs.mkdir(outDir, { recursive: true });

    const shouldOptimize = ext === '.png' || ext === '.jpg' || ext === '.jpeg';
    const outName = shouldOptimize ? `${baseName}.webp` : path.posix.basename(relFromMedia);
    const outPath = path.join(outDir, outName);
    const relOutUrl = relDir === '.' ? outName : `${relDir}/${outName}`;
    const publicUrl = `/docs-media/${relOutUrl}`;

    MEDIA_SRC_MAP.set(`docx/media/${relFromMedia}`, publicUrl);
    MEDIA_SRC_MAP.set(`media/${relFromMedia}`, publicUrl);
    expectedOutFiles.add(path.resolve(outPath));

    const srcStat = await fs.stat(srcPath);
    const needBuild = !(await exists(outPath)) || (await fs.stat(outPath)).mtimeMs < srcStat.mtimeMs;
    if (needBuild) {
      if (shouldOptimize) {
        await sharp(srcPath)
          .resize({ width: 960, withoutEnlargement: true })
          .webp({ quality: 84 })
          .toFile(outPath);
        optimized++;
      } else {
        await fs.copyFile(srcPath, outPath);
        copied++;
      }
    }
  }

  // Prune stale generated media files and empty directories
  const existingOut = await collectFilesRecursive(OUT_MEDIA_DIR);
  for (const full of existingOut) {
    if (!expectedOutFiles.has(path.resolve(full))) {
      await fs.unlink(full);
    }
  }
  await pruneEmptyDirs(OUT_MEDIA_DIR, true);

  if (!quiet && (optimized > 0 || copied > 0)) {
    console.log(`[sync-docs] media updated: ${optimized} optimized, ${copied} copied`);
  }
}

function parseSimpleValue(rawVal) {
  const trimmed = rawVal.trim();
  if ((trimmed.startsWith('"') && trimmed.endsWith('"')) || (trimmed.startsWith("'") && trimmed.endsWith("'"))) {
    return trimmed.slice(1, -1);
  }
  if (trimmed === 'true') return true;
  if (trimmed === 'false') return false;
  if (/^-?\d+$/.test(trimmed)) return Number(trimmed);
  return trimmed;
}

function parseDirectiveAttrs(str) {
  const meta = {};
  const attrRegex = /([a-zA-Z][\w-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s]+))/g;
  let m;
  while ((m = attrRegex.exec(str)) !== null) {
    const key = m[1].toLowerCase();
    const val = m[2] ?? m[3] ?? m[4] ?? '';
    meta[key] = parseSimpleValue(val);
  }
  return meta;
}

function parseDocSource(raw) {
  let body = raw.replace(/^\uFEFF/, '').replace(/\r\n/g, '\n');
  const meta = {};

  // 1. Optional YAML frontmatter
  const fmMatch = body.match(/^---\n([\s\S]*?)\n---\n?/);
  if (fmMatch) {
    for (const line of fmMatch[1].split('\n')) {
      const kv = line.match(/^\s*([a-zA-Z][\w-]*)\s*:\s*(.+?)\s*$/);
      if (kv) meta[kv[1].toLowerCase()] = parseSimpleValue(kv[2]);
    }
    body = body.slice(fmMatch[0].length);
  }

  // 2. Optional GitHub-invisible inline directive: <!-- doc: group=features order=3 title="..." publish=false -->
  const headSlice = body.slice(0, 600);
  const dirMatch = headSlice.match(/<!--\s*doc:\s*([\s\S]*?)-->/i);
  if (dirMatch) {
    Object.assign(meta, parseDirectiveAttrs(dirMatch[1]));
    body = body.replace(dirMatch[0], '');
  }

  return { meta, body: body.trim() };
}

function normalizeSlugPart(part) {
  return part
    .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
    .toLowerCase()
    .replace(/[_\s]+/g, '-')
    .replace(/[^a-z0-9-]+/g, '-')
    .replace(/-+/g, '-')
    .replace(/^-|-$/g, '');
}

function parseDocPathMeta(relFromDocx) {
  const posix = normalizePosix(relFromDocx);
  const dir = path.posix.dirname(posix);
  const fileName = path.posix.basename(posix);
  if (!/\.md$/i.test(fileName)) return null;

  let base = fileName.slice(0, -3);
  let explicitLocale = null;

  if (/(?:\.|_|-)en$/i.test(base)) {
    explicitLocale = 'en';
    base = base.replace(/(?:\.|_|-)en$/i, '');
  } else if (/(?:\.|_-?)zh(?:-?hans|-?cn)?$/i.test(base) || /(?:_|-|\.)zh(?:-hans|-cn)?$/i.test(base)) {
    explicitLocale = 'zh-cn';
    base = base.replace(/(?:\.|_|-)zh(?:-?hans|-?cn)?$/i, '');
  }

  const slugName = normalizeSlugPart(base);
  if (!slugName) return null;

  const slug =
    dir === '.'
      ? slugName
      : `${dir
          .split('/')
          .map(normalizeSlugPart)
          .filter(Boolean)
          .join('/')}/${slugName}`;

  return {
    relFromDocx: posix,
    sourceRelPath: `docx/${posix}`,
    slug,
    explicitLocale,
  };
}

function detectLocaleFromContent(text) {
  const stripped = text
    .replace(/(```[\s\S]*?```|~~~[\s\S]*?~~~)/g, '')
    .replace(/`[^`\n]+`/g, '')
    .replace(/https?:\/\/\S+/g, '')
    .replace(/<[^>]+>/g, '');
  const cjkCount = (stripped.match(/[\u4e00-\u9fff]/g) ?? []).length;
  const latinCount = (stripped.match(/[A-Za-z]/g) ?? []).length;
  if (cjkCount >= 10) return 'zh-cn';
  if (cjkCount + latinCount > 0 && cjkCount / (cjkCount + latinCount) >= 0.15) return 'zh-cn';
  return 'en';
}

function extractTitle(body, fallbackSlug) {
  const stripped = body.replace(/^<div\s+align="center">[\s\S]*?<\/div>\s*\n*/i, '').trim();
  const h1 = stripped.match(/^#\s+(.+)$/m);
  if (h1) return h1[1].trim();
  const last = fallbackSlug.split('/').pop() ?? fallbackSlug;
  return last
    .split('-')
    .map((w) => (w ? w[0].toUpperCase() + w.slice(1) : w))
    .join(' ');
}

function extractDescription(cleanedBody, fallbackTitle) {
  const withoutCode = cleanedBody.replace(/(```[\s\S]*?```|~~~[\s\S]*?~~~)/g, '');
  const paragraphs = withoutCode.split(/\n{2,}/);
  for (const p of paragraphs) {
    const line = p
      .replace(/^#+\s+.*$/gm, '')
      .replace(/^>\s*/gm, '')
      .replace(/<[^>]+>/g, ' ')
      .replace(/!\[[^\]]*\]\([^)]+\)/g, '')
      .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
      .replace(/`([^`]+)`/g, '$1')
      .replace(/\*\*([^*]+)\*\*/g, '$1')
      .replace(/\*([^*]+)\*/g, '$1')
      .replace(/\s+/g, ' ')
      .trim();
    if (!line || line.startsWith('|') || line.startsWith('---')) continue;
    return line.length > 120 ? `${line.slice(0, 117).trim()}…` : line;
  }
  return fallbackTitle;
}

async function discoverDocxFiles() {
  const docxRoot = path.join(REPO_ROOT, 'docx');
  const absFiles = await collectFilesRecursive(docxRoot, { skipMedia: true });
  const records = [];

  for (const absPath of absFiles) {
    const relFromDocx = path.relative(docxRoot, absPath);
    const parsedPath = parseDocPathMeta(relFromDocx);
    if (!parsedPath) continue;

    const raw = await fs.readFile(absPath, 'utf8');
    const { meta, body } = parseDocSource(raw);
    if (meta.publish === false || meta.draft === true) continue;

    records.push({ ...parsedPath, absPath, raw, meta, body });
  }

  // Group by slug so explicit sibling suffixes inform unmarked files
  const bySlug = new Map();
  for (const rec of records) {
    if (!bySlug.has(rec.slug)) bySlug.set(rec.slug, []);
    bySlug.get(rec.slug).push(rec);
  }

  for (const group of bySlug.values()) {
    const hasExplicitEn = group.some((r) => r.explicitLocale === 'en');
    const hasExplicitZh = group.some((r) => r.explicitLocale === 'zh-cn');
    for (const rec of group) {
      if (rec.meta.lang === 'en' || rec.meta.locale === 'en') {
        rec.locale = 'en';
      } else if (rec.meta.lang === 'zh' || rec.meta.lang === 'zh-cn' || rec.meta.locale === 'zh-cn') {
        rec.locale = 'zh-cn';
      } else if (rec.explicitLocale) {
        rec.locale = rec.explicitLocale;
      } else if (hasExplicitEn && !hasExplicitZh) {
        rec.locale = 'zh-cn';
      } else if (hasExplicitZh && !hasExplicitEn) {
        rec.locale = 'en';
      } else {
        rec.locale = detectLocaleFromContent(rec.body);
      }
    }
  }

  return records;
}

function buildSourceMap(records) {
  const map = {
    'README.md': '/docs/',
    'README_EN.md': '/en/docs/',
    'docx/usage.md': '/docs/install/',
    'docx/usage.en.md': '/en/docs/install/',
  };

  for (const rec of records) {
    if (rec.sourceRelPath === 'docx/usage.md' || rec.sourceRelPath === 'docx/usage.en.md') continue;
    map[rec.sourceRelPath] = rec.locale === 'en' ? `/en/docs/${rec.slug}/` : `/docs/${rec.slug}/`;
  }
  return map;
}

function resolveMediaUrl(rawSrc, sourceRelPath) {
  if (/^(https?:|\/docs-media\/|data:)/i.test(rawSrc)) return rawSrc;
  const sourceDir = path.posix.dirname(sourceRelPath);
  const resolved = normalizePosix(path.posix.join(sourceDir, rawSrc));
  const ext = path.extname(resolved).toLowerCase();
  const webpVariant =
    ext === '.png' || ext === '.jpg' || ext === '.jpeg'
      ? `${resolved.slice(0, -ext.length)}.webp`
      : null;
  const mapped =
    MEDIA_SRC_MAP.get(resolved) ??
    MEDIA_SRC_MAP.get(normalizePosix(rawSrc)) ??
    (webpVariant ? MEDIA_SRC_MAP.get(webpVariant) : undefined);
  if (!mapped) {
    throw new Error(`[sync-docs] Unmapped or disallowed media asset "${rawSrc}" in ${sourceRelPath}`);
  }
  return mapped;
}

function resolveDocLink(rawHref, sourceRelPath) {
  const trimmed = rawHref.trim();
  if (!trimmed || /^(https?:|mailto:|tel:|\/docs\/|\/en\/docs\/|\/#?)/i.test(trimmed)) {
    return trimmed;
  }

  if (trimmed.startsWith('#')) {
    const anchor = trimmed.slice(1);
    if (sourceRelPath === 'docx/usage.md' && USAGE_ANCHOR_ROUTES[anchor]) {
      return `${USAGE_ANCHOR_ROUTES[anchor]}#${anchor}`;
    }
    if (sourceRelPath === 'docx/usage.en.md' && USAGE_ANCHOR_ROUTES[anchor]) {
      return `/en${USAGE_ANCHOR_ROUTES[anchor]}#${anchor}`;
    }
    return trimmed;
  }

  const hashIdx = trimmed.indexOf('#');
  const rawPath = hashIdx >= 0 ? trimmed.slice(0, hashIdx) : trimmed;
  const hash = hashIdx >= 0 ? trimmed.slice(hashIdx + 1) : '';
  const hasTrailingSlash = rawPath.endsWith('/');

  const sourceDir = path.posix.dirname(sourceRelPath);
  const resolved = normalizePosix(path.posix.join(sourceDir, rawPath));

  if (DOC_SOURCE_MAP[resolved]) {
    if (resolved === 'docx/usage.md' && hash && USAGE_ANCHOR_ROUTES[hash]) {
      return `${USAGE_ANCHOR_ROUTES[hash]}#${hash}`;
    }
    if (resolved === 'docx/usage.en.md' && hash && USAGE_ANCHOR_ROUTES[hash]) {
      return `/en${USAGE_ANCHOR_ROUTES[hash]}#${hash}`;
    }
    return hash ? `${DOC_SOURCE_MAP[resolved]}#${hash}` : DOC_SOURCE_MAP[resolved];
  }

  // Known public repository source/license paths -> GitHub web links
  const cleanRel = resolved.replace(/\/$/, '');
  const allowedRepoPrefix =
    /^(LICENSE|NOTICE|local\.properties\.example|app(\/|$)|window-core(\/|$)|blur-compose(\/|$)|platform-contracts(\/|$)|licenses(\/|$))/;
  if (allowedRepoPrefix.test(cleanRel)) {
    const mode = hasTrailingSlash ? 'tree' : 'blob';
    return `${GITHUB_BASE}/${mode}/main/${cleanRel}${hasTrailingSlash ? '/' : ''}${hash ? `#${hash}` : ''}`;
  }

  throw new Error(`[sync-docs] Unmapped internal link "${rawHref}" (resolved "${resolved}") in ${sourceRelPath}`);
}

function convertTableToGallery(tableHtml, sourceRelPath) {
  const cells = [];
  const tdRegex = /<td\b[^>]*>([\s\S]*?)<\/td>/gi;
  let match;
  while ((match = tdRegex.exec(tableHtml)) !== null) {
    const cell = match[1];
    const imgMatch = cell.match(/<img\b[^>]*src="([^"]+)"[^>]*>/i);
    if (!imgMatch) continue;
    const altMatch = imgMatch[0].match(/alt="([^"]*)"/i);
    const src = resolveMediaUrl(imgMatch[1], sourceRelPath);
    const alt = escapeAttr(altMatch ? altMatch[1] : '');
    const subMatch = cell.match(/<sub\b[^>]*>([\s\S]*?)<\/sub>/i);
    const caption = subMatch ? formatCaption(subMatch[1]) : stripTags(cell);
    const figcaption = caption ? `<figcaption>${caption}</figcaption>` : '';
    cells.push(
      `<figure class="mw-doc-figure"><img src="${src}" alt="${alt}" loading="lazy" decoding="async" />${figcaption}</figure>`
    );
  }

  if (cells.length === 0) return tableHtml;
  const cols = cells.length === 2 ? 'mw-cols-2' : cells.length === 1 ? 'mw-cols-1' : 'mw-cols-3';
  return `<div class="mw-doc-gallery ${cols}">${cells.join('')}</div>`;
}

function transformMarkdownOutsideCode(content, fn) {
  const fenceRegex = /(```[\s\S]*?```|~~~[\s\S]*?~~~)/g;
  const parts = content.split(fenceRegex);
  return parts.map((part, idx) => (idx % 2 === 1 ? part : fn(part))).join('');
}

function headingSlug(text) {
  return text
    .trim()
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\s-]/gu, '')
    .replace(/\s+/g, '-');
}

function transformProse(md, sourceRelPath) {
  return transformMarkdownOutsideCode(md, (chunk) => {
    let out = chunk.replace(/\r\n/g, '\n');

    out = out.replace(/<details>([\s\S]*?)<\/details>/gi, (_all, inner) => {
      const converted = inner.replace(/<table\b[^>]*>[\s\S]*?<\/table>/gi, (tbl) =>
        convertTableToGallery(tbl, sourceRelPath)
      );
      return `<details class="mw-doc-details">${converted.trim()}\n</details>`;
    });

    out = out.replace(/<table\b[^>]*>[\s\S]*?<\/table>/gi, (tbl) =>
      convertTableToGallery(tbl, sourceRelPath)
    );

    out = out.replace(/<p\s+align="center">\s*([\s\S]*?)<\/p>/gi, (_all, inner) => {
      const imgMatch = inner.match(/<img\b[^>]*src="([^"]+)"[^>]*>/i);
      if (!imgMatch) return _all;
      const altMatch = imgMatch[0].match(/alt="([^"]*)"/i);
      const src = resolveMediaUrl(imgMatch[1], sourceRelPath);
      const alt = escapeAttr(altMatch ? altMatch[1] : '');
      const subMatch = inner.match(/<sub\b[^>]*>([\s\S]*?)<\/sub>/i);
      const caption = subMatch ? formatCaption(subMatch[1]) : '';
      const figcaption = caption ? `<figcaption>${caption}</figcaption>` : '';
      return `<figure class="mw-doc-figure mw-doc-figure-single"><img src="${src}" alt="${alt}" loading="lazy" decoding="async" />${figcaption}</figure>`;
    });

    out = out.replace(
      /<a\s+name="([^"]+)"><\/a>([ \t]*\n+)((#{1,6})\s+([^\n]+))/gi,
      (all, anchorId, _gap, fullHeading, _hashes, headingText) =>
        headingSlug(headingText) === anchorId.toLowerCase() ? fullHeading : all
    );

    out = out.replace(/<a\s+name="([^"]+)"><\/a>/gi, '<span id="$1" class="mw-anchor"></span>');

    out = out.replace(/(`[^`\n]+`)|(!?\[([^\]]*)\]\(([^)\s]+)\))/g, (all, codeSpan, _link, label, href) => {
      if (codeSpan) return codeSpan;
      if (all.startsWith('!')) {
        return `![${label}](${resolveMediaUrl(href, sourceRelPath)})`;
      }
      return `[${label}](${resolveDocLink(href, sourceRelPath)})`;
    });

    return out;
  });
}

function stripLeadingTitleAndNav(md) {
  let out = md.replace(/\r\n/g, '\n').trim();
  out = out.replace(/^<div\s+align="center">[\s\S]*?<\/div>\s*\n*/i, '');
  out = out.replace(/^#\s+[^\n]+\n+/, '');
  out = out.replace(/^(?:\[[^\]]+\]\([^)]+\)(?:\s*·\s*)?){2,}\n+/, '');
  out = out.replace(/\n+---\s*\n+\[[^\]]+\]\([^)]+\)(?:\s*·\s*\[[^\]]+\]\([^)]+\))*\s*$/g, '');
  return out.trim();
}

function splitMarkdownSections(md) {
  const normalized = md.replace(/\r\n/g, '\n');
  const lines = normalized.split('\n');
  const sections = [];
  let currentKey = '__intro__';
  let buffer = [];
  let inFence = false;

  const flush = () => {
    sections.push({ key: currentKey, body: buffer.join('\n').trim() });
    buffer = [];
  };

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (/^(```|~~~)/.test(line.trim())) inFence = !inFence;

    if (!inFence && /^##\s+/.test(line)) {
      let pendingAnchor = '';
      while (buffer.length > 0 && buffer[buffer.length - 1].trim() === '') buffer.pop();
      if (buffer.length > 0 && /^<a\s+name="[^"]+"><\/a>$/.test(buffer[buffer.length - 1].trim())) {
        pendingAnchor = buffer.pop().trim();
      }
      flush();
      currentKey = line.replace(/^##\s+/, '').trim();
      if (pendingAnchor) buffer.push(pendingAnchor, '');
    }
    buffer.push(line);
  }
  flush();
  return sections;
}

function buildFrontmatter({ title, description, editUrl, sidebarOrder }) {
  const lines = [
    '---',
    `title: ${JSON.stringify(title)}`,
    `description: ${JSON.stringify(description)}`,
    `editUrl: ${JSON.stringify(editUrl)}`,
  ];
  if (typeof sidebarOrder === 'number') {
    lines.push('sidebar:');
    lines.push(`  order: ${sidebarOrder}`);
  }
  lines.push('---', '');
  return lines.join('\n');
}

function getSection(sections, heading) {
  const found = sections.find((s) => s.key === heading);
  if (!found) {
    throw new Error(`[sync-docs] Expected section "## ${heading}" not found`);
  }
  return found.body;
}

function verifyGeneratedContent(filePath, content) {
  transformMarkdownOutsideCode(content, (chunk) => {
    const badMdLink = chunk.match(/\]\((?!https?:\/\/|\/docs\/|\/en\/docs\/)([^)#\s]*\.md(?:#[^)]*)?)\)/i);
    if (badMdLink) {
      throw new Error(`[sync-docs] Unresolved relative Markdown link "${badMdLink[1]}" in ${filePath}`);
    }
    const badImg = chunk.match(/src="(?:media|docx\/media|\.\.\/docx\/media)\/[^"]+"/i);
    if (badImg) {
      throw new Error(`[sync-docs] Unresolved media path "${badImg[0]}" in ${filePath}`);
    }
    const badLeak = chunk.match(
      /\]\([^)]*(blur-compose\/DESIGN\.md|blur-compose\/README\.md|docx\/media\/README\.md|local\.properties(?!\.example))[^)]*\)/i
    );
    if (badLeak) {
      throw new Error(`[sync-docs] Disallowed link "${badLeak[0]}" leaked into ${filePath}`);
    }
    return chunk;
  });
}

async function writeDoc(relOutPath, frontmatter, body) {
  const fullPath = path.join(OUT_DOCS_DIR, relOutPath);
  await fs.mkdir(path.dirname(fullPath), { recursive: true });
  const content = `${frontmatter}\n${body.trim()}\n`;
  verifyGeneratedContent(relOutPath, content);
  await fs.writeFile(fullPath, content, 'utf8');
}

function createSidebarItem({ label, enLabel, slug, order }) {
  const item = { label, slug, order };
  if (enLabel && enLabel !== label) {
    item.translations = { en: enLabel };
  }
  return item;
}

function buildSidebar(extraEntries) {
  const buckets = new Map();
  const groupDefs = SIDEBAR_GROUPS.map((g) => ({ ...g }));
  for (const g of groupDefs) buckets.set(g.key, []);

  // Core built-in routes matching exact existing structure
  buckets.get('getting-started').push(
    createSidebarItem({ label: '项目概览', enLabel: 'Overview', slug: 'docs', order: 1 }),
    createSidebarItem({ label: '安装与配置', enLabel: 'Installation & Setup', slug: 'docs/install', order: 2 })
  );
  buckets.get('features').push(
    createSidebarItem({ label: '打开小窗', enLabel: 'Opening Windows', slug: 'docs/launch', order: 1 }),
    createSidebarItem({ label: '窗口操控与设置', enLabel: 'Window Controls & Settings', slug: 'docs/windows', order: 2 })
  );
  buckets.get('compatibility').push(
    createSidebarItem({ label: '兼容性说明', enLabel: 'Compatibility', slug: 'docs/compatibility', order: 1 })
  );

  for (const entry of extraEntries) {
    const groupKey = entry.group || 'more';
    if (!buckets.has(groupKey)) {
      const display = groupKey
        .split('-')
        .map((w) => (w ? w[0].toUpperCase() + w.slice(1) : w))
        .join(' ');
      groupDefs.push({ key: groupKey, label: display, enLabel: display });
      buckets.set(groupKey, []);
    }
    buckets.get(groupKey).push(createSidebarItem(entry));
  }

  return groupDefs
    .map((g) => {
      const items = (buckets.get(g.key) ?? [])
        .sort((a, b) => a.order - b.order || a.slug.localeCompare(b.slug))
        .map(({ order: _order, ...rest }) => rest);
      if (items.length === 0) return null;
      return {
        label: g.label,
        translations: { en: g.enLabel },
        items,
      };
    })
    .filter(Boolean);
}

async function writeSidebarIfChanged(sidebar) {
  await fs.mkdir(path.dirname(OUT_SIDEBAR_FILE), { recursive: true });
  const nextJson = `${JSON.stringify(sidebar, null, 2)}\n`;
  let prevJson = null;
  if (await exists(OUT_SIDEBAR_FILE)) {
    prevJson = await fs.readFile(OUT_SIDEBAR_FILE, 'utf8');
  }
  if (prevJson !== nextJson) {
    await fs.writeFile(OUT_SIDEBAR_FILE, nextJson, 'utf8');
    return true;
  }
  return false;
}

export async function syncDocs({ quiet = false } = {}) {
  await syncMedia(quiet);

  // Clean output markdown folder before regenerating from single source of truth
  await fs.rm(OUT_DOCS_DIR, { recursive: true, force: true });
  await fs.mkdir(OUT_DOCS_DIR, { recursive: true });

  const discovered = await discoverDocxFiles();
  DOC_SOURCE_MAP = buildSourceMap(discovered);

  const bySlug = new Map();
  for (const rec of discovered) {
    if (!bySlug.has(rec.slug)) bySlug.set(rec.slug, {});
    bySlug.get(rec.slug)[rec.locale] = rec;
  }

  const [readmeZhRaw, readmeEnRaw] = await Promise.all([
    fs.readFile(path.join(REPO_ROOT, 'README.md'), 'utf8'),
    fs.readFile(path.join(REPO_ROOT, 'README_EN.md'), 'utf8'),
  ]);

  let zhCount = 0;
  let enCount = 0;

  // --- 1. Overview (README.md & README_EN.md) ---
  const readmeZhClean = stripLeadingTitleAndNav(readmeZhRaw);
  const readmeZhSections = splitMarkdownSections(readmeZhClean);
  await writeDoc(
    'docs/index.md',
    buildFrontmatter({
      title: '项目概览',
      description: 'MiniWindow 原生及类原生 Android 多任务小窗项目简介、主要功能、工作原理与开源许可。',
      editUrl: `${GITHUB_BASE}/blob/main/README.md`,
      sidebarOrder: 1,
    }),
    transformProse(readmeZhClean, 'README.md')
  );
  zhCount++;

  const readmeEnClean = stripLeadingTitleAndNav(readmeEnRaw);
  const readmeEnSections = splitMarkdownSections(readmeEnClean);
  await writeDoc(
    'en/docs/index.md',
    buildFrontmatter({
      title: 'Overview',
      description: 'Introduction, key features, architecture, and licensing for MiniWindow on stock and near-stock Android.',
      editUrl: `${GITHUB_BASE}/blob/main/README_EN.md`,
      sidebarOrder: 1,
    }),
    transformProse(readmeEnClean, 'README_EN.md')
  );
  enCount++;

  // --- 2. Core Usage 3-Page Split (ZH & EN) ---
  const usageZhRec = bySlug.get('usage')?.['zh-cn'];
  const usageEnRec = bySlug.get('usage')?.en;
  if (!usageZhRec) throw new Error('[sync-docs] Missing required docx/usage.md');

  const usageZhClean = stripLeadingTitleAndNav(usageZhRec.body);
  const usageZhSections = splitMarkdownSections(usageZhClean);
  const usageZhSetupBody = getSection(usageZhSections, '安装与配置').replace(
    /^((?:<a\s+name="[^"]+"><\/a>\s*\n*)?)##\s+安装与配置\s*\n+/i,
    '$1'
  );

  await writeDoc(
    'docs/install.md',
    buildFrontmatter({
      title: '安装与配置',
      description: 'MiniWindow 安装前提、模块作用域启用、悬浮窗权限与保活服务配置步骤。',
      editUrl: `${GITHUB_BASE}/blob/main/docx/usage.md`,
      sidebarOrder: 2,
    }),
    transformProse(usageZhSetupBody, 'docx/usage.md')
  );
  zhCount++;

  await writeDoc(
    'docs/launch.md',
    buildFrontmatter({
      title: '打开小窗',
      description: '通过快捷设置磁贴、全局侧边栏、桌面上滑悬停与通知小窗打开应用。',
      editUrl: `${GITHUB_BASE}/blob/main/docx/usage.md`,
      sidebarOrder: 1,
    }),
    transformProse(
      [
        getSection(usageZhSections, '快捷磁贴'),
        getSection(usageZhSections, '侧边栏'),
        getSection(usageZhSections, '上滑悬停'),
        getSection(usageZhSections, '通知小窗'),
      ].join('\n\n'),
      'docx/usage.md'
    )
  );
  zhCount++;

  await writeDoc(
    'docs/windows.md',
    buildFrontmatter({
      title: '窗口操控与设置',
      description: '移动、缩放、旋转、多窗并行、迷你窗贴边收纳以及窗口布局、帧率与外观设置。',
      editUrl: `${GITHUB_BASE}/blob/main/docx/usage.md`,
      sidebarOrder: 2,
    }),
    transformProse(
      [
        getSection(usageZhSections, '窗口操作'),
        getSection(usageZhSections, '迷你窗与贴边收纳'),
        getSection(usageZhSections, '窗口设置'),
      ].join('\n\n'),
      'docx/usage.md'
    )
  );
  zhCount++;

  let usageEnSections = null;
  if (usageEnRec) {
    const usageEnClean = stripLeadingTitleAndNav(usageEnRec.body);
    usageEnSections = splitMarkdownSections(usageEnClean);
    const usageEnSetupBody = getSection(usageEnSections, 'Setup & Configuration').replace(
      /^((?:<a\s+name="[^"]+"><\/a>\s*\n*)?)##\s+Setup & Configuration\s*\n+/i,
      '$1'
    );

    await writeDoc(
      'en/docs/install.md',
      buildFrontmatter({
        title: 'Installation & Setup',
        description: 'Prerequisites, module scope activation, overlay permission, and keep-alive service setup for MiniWindow.',
        editUrl: `${GITHUB_BASE}/blob/main/docx/usage.en.md`,
        sidebarOrder: 2,
      }),
      transformProse(usageEnSetupBody, 'docx/usage.en.md')
    );
    enCount++;

    await writeDoc(
      'en/docs/launch.md',
      buildFrontmatter({
        title: 'Opening Windows',
        description: 'Open floating windows using the Quick Settings tile, global sidebar, swipe-up gesture, or notification bridge.',
        editUrl: `${GITHUB_BASE}/blob/main/docx/usage.en.md`,
        sidebarOrder: 1,
      }),
      transformProse(
        [
          getSection(usageEnSections, 'Quick Settings Tile'),
          getSection(usageEnSections, 'Sidebar'),
          getSection(usageEnSections, 'Swipe-up & Hold'),
          getSection(usageEnSections, 'Notification Bridge'),
        ].join('\n\n'),
        'docx/usage.en.md'
      )
    );
    enCount++;

    await writeDoc(
      'en/docs/windows.md',
      buildFrontmatter({
        title: 'Window Controls & Settings',
        description: 'Move, resize, rotate, multitask, edge-dock mini windows, and customize layout, frame rate, and appearance.',
        editUrl: `${GITHUB_BASE}/blob/main/docx/usage.en.md`,
        sidebarOrder: 2,
      }),
      transformProse(
        [
          getSection(usageEnSections, 'Window Controls'),
          getSection(usageEnSections, 'Mini Windows & Edge Dock'),
          getSection(usageEnSections, 'Window Settings'),
        ].join('\n\n'),
        'docx/usage.en.md'
      )
    );
    enCount++;
  }

  // --- 3. Core Compatibility (ZH & EN) ---
  const faqZhRec = bySlug.get('faq')?.['zh-cn'];
  const faqEnRec = bySlug.get('faq')?.en;
  if (!faqZhRec) throw new Error('[sync-docs] Missing required docx/faq.md');

  const faqZhSections = splitMarkdownSections(stripLeadingTitleAndNav(faqZhRec.body));
  const compatZhSection =
    readmeZhSections.find((s) => s.key === '系统要求、兼容性与已知限制') ??
    getSection(readmeZhSections, '兼容性');
  const compatZhBody = [
    transformProse(typeof compatZhSection === 'string' ? compatZhSection : compatZhSection.body, 'README.md'),
    '## 运行环境与桌面适配',
    transformProse(
      getSection(usageZhSections, '安装与配置')
        .replace(/^<a\s+name="[^"]+"><\/a>\s*/i, '')
        .replace(/^##\s+安装与配置\s*/i, '')
        .split('\n\n')[0],
      'docx/usage.md'
    ),
    transformProse(getSection(faqZhSections, '上滑悬停没有触发'), 'docx/faq.md'),
    transformProse(getSection(faqZhSections, '为什么提示重启'), 'docx/faq.md'),
    '## 通知接管边界',
    transformProse(
      getSection(usageZhSections, '通知小窗')
        .split('\n\n')
        .find((p) => p.includes('仅处理可清除')) ?? '',
      'docx/usage.md'
    ),
  ].join('\n\n');

  await writeDoc(
    'docs/compatibility.md',
    buildFrontmatter({
      title: '兼容性说明',
      description: '系统版本、Xposed 框架、桌面手势适配、内核重启机制与通知接管范围说明。',
      editUrl: `${GITHUB_BASE}/blob/main/README.md`,
      sidebarOrder: 1,
    }),
    compatZhBody
  );
  zhCount++;

  if (usageEnSections && faqEnRec) {
    const faqEnSections = splitMarkdownSections(stripLeadingTitleAndNav(faqEnRec.body));
    const compatEnSection = getSection(readmeEnSections, 'Requirements, Compatibility & Known Limitations');
    const compatEnBody = [
      transformProse(compatEnSection, 'README_EN.md'),
      '## Environment & Launcher Notes',
      transformProse(
        getSection(usageEnSections, 'Setup & Configuration')
          .replace(/^<a\s+name="[^"]+"><\/a>\s*/i, '')
          .replace(/^##\s+Setup & Configuration\s*/i, '')
          .split('\n\n')[0],
        'docx/usage.en.md'
      ),
      transformProse(getSection(faqEnSections, 'Swipe-up & hold is not triggering'), 'docx/faq.en.md'),
      transformProse(getSection(faqEnSections, 'Why does it ask for a reboot?'), 'docx/faq.en.md'),
      '## Notification Bridge Scope',
      transformProse(
        getSection(usageEnSections, 'Notification Bridge')
          .split('\n\n')
          .find((p) => p.includes('Only dismissible')) ?? '',
        'docx/usage.en.md'
      ),
    ].join('\n\n');

    await writeDoc(
      'en/docs/compatibility.md',
      buildFrontmatter({
        title: 'Compatibility',
        description: 'Android versions, Xposed frameworks, launcher gesture notes, kernel reboot policy, and notification bridge scope.',
        editUrl: `${GITHUB_BASE}/blob/main/README_EN.md`,
        sidebarOrder: 1,
      }),
      compatEnBody
    );
    enCount++;
  }

  // --- 4. Built-in pairs & all future auto-discovered docx/*.md documents ---
  const sidebarExtras = [];
  const sortedSlugs = Array.from(bySlug.keys())
    .filter((slug) => !CORE_SLUGS.has(slug))
    .sort((a, b) => a.localeCompare(b));

  for (const slug of sortedSlugs) {
    const pair = bySlug.get(slug);
    const zhRec = pair['zh-cn'];
    const enRec = pair.en;
    const builtin = BUILTIN_DOC_META[slug];

    const group = String(zhRec?.meta.group ?? enRec?.meta.group ?? builtin?.group ?? 'more');
    const order = Number(zhRec?.meta.order ?? enRec?.meta.order ?? builtin?.order ?? 100);

    let zhLabel = null;
    let enLabel = null;

    if (zhRec) {
      const cleaned = stripLeadingTitleAndNav(zhRec.body);
      const title = String(zhRec.meta.title ?? builtin?.zh?.title ?? extractTitle(zhRec.body, slug));
      const description = String(
        zhRec.meta.description ?? builtin?.zh?.description ?? extractDescription(cleaned, title)
      );
      zhLabel = title;
      await writeDoc(
        `docs/${slug}.md`,
        buildFrontmatter({
          title,
          description,
          editUrl: `${GITHUB_BASE}/blob/main/${zhRec.sourceRelPath}`,
          sidebarOrder: order,
        }),
        transformProse(cleaned, zhRec.sourceRelPath)
      );
      zhCount++;
    }

    if (enRec) {
      const cleaned = stripLeadingTitleAndNav(enRec.body);
      const title = String(enRec.meta.title ?? builtin?.en?.title ?? extractTitle(enRec.body, slug));
      const description = String(
        enRec.meta.description ?? builtin?.en?.description ?? extractDescription(cleaned, title)
      );
      enLabel = title;
      const transformed = transformProse(cleaned, enRec.sourceRelPath);

      await writeDoc(
        `en/docs/${slug}.md`,
        buildFrontmatter({
          title,
          description,
          editUrl: `${GITHUB_BASE}/blob/main/${enRec.sourceRelPath}`,
          sidebarOrder: order,
        }),
        transformed
      );
      enCount++;

      // Ensure root-locale sidebar never breaks for English-only docs
      if (!zhRec) {
        zhLabel = title;
        const notice = ':::note[仅英文版本]\n本文档暂无简体中文版本，以下显示英文原稿。\n:::\n\n';
        await writeDoc(
          `docs/${slug}.md`,
          buildFrontmatter({
            title,
            description,
            editUrl: `${GITHUB_BASE}/blob/main/${enRec.sourceRelPath}`,
            sidebarOrder: order,
          }),
          `${notice}${transformed}`
        );
        zhCount++;
      }
    }

    sidebarExtras.push({
      group,
      order,
      slug: `docs/${slug}`,
      label: zhLabel ?? enLabel ?? slug,
      enLabel: enLabel ?? zhLabel ?? slug,
    });
  }

  const sidebar = buildSidebar(sidebarExtras);
  const sidebarChanged = await writeSidebarIfChanged(sidebar);

  if (!quiet) {
    console.log(
      `[sync-docs] generated ${zhCount} zh-CN docs and ${enCount} en docs from repository sources${sidebarChanged ? ' (sidebar updated)' : ''}.`
    );
  }

  return { sidebarChanged, zhCount, enCount };
}

const isDirectRun =
  process.argv[1] && path.resolve(process.argv[1]) === path.resolve(__filename);

if (isDirectRun) {
  syncDocs().catch((err) => {
    console.error(err);
    process.exit(1);
  });
}
