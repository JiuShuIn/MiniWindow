# MiniWindow Website & Docs (`/web`)

Static official website and documentation center built with **Astro**, **Starlight**, **TypeScript**, and **Tailwind CSS 4**.
All homepage animations, videos, screenshots, fonts (`Google Sans Variable`), and documentation media are self-hosted and bundled locally at build time.

## Single Source of Truth (Zero-Config Auto-Sync)

Docs under `/docs/` (and `/en/docs/`) and the sidebar config (`src/generated/docs-sidebar.json`) are generated automatically by `scripts/sync-docs.mjs` before `dev`, `check`, and `build` from:

- `README.md` / `README_EN.md`
- All public `docx/**/*.md` files (excluding `docx/media/`, `_`-prefixed drafts, and dotfiles)
- All images under `docx/media/` (`.png` / `.jpg` / `.jpeg` compressed to WebP in `public/docs-media/`, `.webp` / `.gif` / `.svg` copied)

See [DOCS_CONVENTION.md](DOCS_CONVENTION.md) for the bilingual file naming rules (`<slug>.md` / `<slug>.en.md`), automatic language detection, and optional inline directives.

## Local Development

```powershell
cd web
npm.cmd install
npm.cmd run dev
```

Note: Pagefind static full-text search index is generated during `npm.cmd run build`; run `npm.cmd run build` then `npm.cmd run preview` to test search locally.

## Check & Build

```powershell
npm.cmd run check
npm.cmd run build
npm.cmd run preview
```

Output is emitted to `web/dist/` (including `/docs/`, `/en/docs/`, `/download/`, `/en/download/`, `/docs-media/`, `/pagefind/`, `robots.txt`, and `sitemap-index.xml`).

## Cloudflare Pages Deployment

- **Build system version**: `v3`
- **Root directory**: `web`
- **Build command**: `npm run build`
- **Build output directory**: `dist`
- **Node version**: `24` (pinned via `web/.node-version`; optionally set env var `NODE_VERSION=24`)
- **Build watch paths (Include)**:
  - `web/*`
  - `docx/*`
  - `README.md`
  - `README_EN.md`
