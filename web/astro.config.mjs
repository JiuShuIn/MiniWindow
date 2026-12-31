// @ts-check
import fs from 'node:fs';
import path from 'node:path';
import { defineConfig } from 'astro/config';
import starlight from '@astrojs/starlight';
import tailwindcss from '@tailwindcss/vite';
import { syncDocs } from './scripts/sync-docs.mjs';

const repoRoot = path.resolve(import.meta.dirname, '..');
const sidebarPath = path.join(import.meta.dirname, 'src', 'generated', 'docs-sidebar.json');
const watchTargets = [
  path.join(repoRoot, 'README.md'),
  path.join(repoRoot, 'README_EN.md'),
  path.join(repoRoot, 'docx'),
];

function loadGeneratedSidebar() {
  try {
    if (fs.existsSync(sidebarPath)) {
      return JSON.parse(fs.readFileSync(sidebarPath, 'utf8'));
    }
  } catch {
    // fallback cleanly if sidebar file has not been generated yet
  }
  return [];
}

/** @returns {import('vite').Plugin} */
function watchSourceDocs() {
  return {
    name: 'miniwindow-watch-source-docs',
    configureServer(server) {
      for (const target of watchTargets) server.watcher.add(target);
      /** @type {ReturnType<typeof setTimeout> | undefined} */
      let timer;
      const scheduleSync = (/** @type {string} */ changedPath) => {
        const normalized = changedPath.replaceAll('\\', '/');
        const isRootReadme =
          (normalized.endsWith('/README.md') || normalized.endsWith('/README_EN.md')) &&
          path.dirname(changedPath) === repoRoot;
        const isDocx = normalized.includes('/docx/');
        if (!isRootReadme && !isDocx) return;
        clearTimeout(timer);
        timer = setTimeout(() => {
          syncDocs({ quiet: true })
            .then((res) => {
              if (res?.sidebarChanged) {
                server.restart().catch(() => {});
              }
            })
            .catch((err) => {
              server.config.logger.error(`[sync-docs] ${err?.message ?? err}`);
            });
        }, 180);
      };
      server.watcher.on('change', scheduleSync);
      server.watcher.on('add', scheduleSync);
      server.watcher.on('unlink', scheduleSync);
    },
  };
}

export default defineConfig({
  site: 'https://miniwindow.jiushuin.com',
  output: 'static',
  build: {
    inlineStylesheets: 'auto',
  },
  integrations: [
    starlight({
      title: {
        'zh-CN': 'MiniWindow 文档',
        en: 'MiniWindow Docs',
      },
      disable404Route: true,
      defaultLocale: 'root',
      locales: {
        root: {
          label: '简体中文',
          lang: 'zh-CN',
        },
        en: {
          label: 'English',
          lang: 'en',
        },
      },
      social: [
        {
          icon: 'github',
          label: 'GitHub',
          href: 'https://github.com/JiuShuIn/MiniWindow',
        },
      ],
      editLink: {
        baseUrl: 'https://github.com/JiuShuIn/MiniWindow/blob/main/',
      },
      customCss: ['./src/styles/docs.css'],
      components: {
        SiteTitle: './src/components/docs/SiteTitle.astro',
        SocialIcons: './src/components/docs/SocialIcons.astro',
        PageTitle: './src/components/docs/PageTitle.astro',
      },
      expressiveCode: {
        themes: ['github-dark-default', 'github-light-default'],
        styleOverrides: {
          borderRadius: '0.85rem',
        },
      },
      sidebar: loadGeneratedSidebar(),
    }),
  ],
  vite: {
    plugins: [tailwindcss(), watchSourceDocs()],
  },
});
