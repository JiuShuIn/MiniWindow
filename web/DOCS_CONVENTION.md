# MiniWindow 文档命名与自动接入规范

官网文档中心由 [sync-docs.mjs](scripts/sync-docs.mjs) 在 `dev` / `check` / `build` 前自动从仓库根目录 `README.md`、`README_EN.md` 与 `docx/` 同步生成，**新增公开文档无需手动修改网站配置**。

## 1. 文件命名规范

统一使用 **小写 `kebab-case`**（单词间用 `-` 连接）：

| 类型 | 命名规则 | 示例 | 生成路由 |
| --- | --- | --- | --- |
| 简体中文（默认） | `docx/<slug>.md` | `docx/gestures.md` | `/docs/gestures/` |
| 英文版本 | `docx/<slug>.en.md` | `docx/gestures.en.md` | `/en/docs/gestures/` |
| 多级分组（可选） | `docx/<dir>/<slug>.md` | `docx/guides/shortcuts.md` | `/docs/guides/shortcuts/` |
| 草稿 / 不发布 | 以 `_` 或 `.` 开头 | `docx/_draft-notes.md` | 自动忽略 |

现有核心映射：

| 原文件名 | 新文件名 | 语言 |
| --- | --- | --- |
| `docx/USAGE.md` / `USAGE_EN.md` | `docx/usage.md` / `usage.en.md` | zh-CN / en |
| `docx/qa_zh-Hans.md` / `qa.md` | `docx/faq.md` / `faq.en.md` | zh-CN / en |
| `docx/AppUpdate.md` / `AppUpdate_EN.md` | `docx/changelog.md` / `changelog.en.md` | zh-CN / en |
| `docx/UPDATE.md` / `UPDATE_EN.md` | `docx/build-log.md` / `build-log.en.md` | zh-CN / en |
| `docx/open_api_zh-Hans.md` / `open_api.md` | `docx/open-api.md` / `open-api.en.md` | zh-CN / en |
| `docx/development_zh-Hans.md` / `development.md` | `docx/development.md` / `development.en.md` | zh-CN / en |

> 仓库根目录 `README.md` 与 `README_EN.md` 保持原名不变。

## 2. 中英文自动判定顺序

1. **文件头部指令或 Frontmatter**：`lang=en` / `lang=zh-cn`（最高优先级）
2. **文件名后缀**：
   - 英文：`.en.md`、`_en.md`、`-en.md`
   - 中文：`.zh.md`、`.zh-cn.md`、`.zh-hans.md`、`_zh.md`、`_zh-cn.md`、`_zh-hans.md`、`-zh-cn.md`、`-zh-hans.md`
3. **同名配对推断**：同一 `<slug>` 若已存在显式 `.en.md` 则无后缀文件判为中文；反之判为英文
4. **正文字符比例**：统计非代码块/非标签正文中汉字数量（汉字 ≥ 10 或占比 ≥ 15% 判为中文，否则英文）

- **仅中文**：生成 `/docs/<slug>/`，`/en/docs/<slug>/` 由 Starlight 自动展示未翻译提示并回退中文
- **仅英文**：生成 `/en/docs/<slug>/`，同时在 `/docs/<slug>/` 生成带「仅英文版本」提示的回退页以保证中文侧边栏完整

## 3. 可选元数据指令（GitHub 上不可见）

默认会自动读取正文首个 `# H1` 作为标题、首段文字作为摘要，并归入「更多文档 / More Docs」。如需指定分组、排序或禁止发布，可在文件顶部添加 HTML 注释指令（也兼容 YAML Frontmatter）：

```markdown
<!-- doc: group=features order=3 title="快捷手势" description="自定义手势说明" -->
```

- `group`：可选 `getting-started`、`features`、`compatibility`、`releases`、`developer`、`more`，或任意自定义分组 key
- `order`：分组内排序数字（越小越靠前）
- `publish=false`：跳过发布到官网

## 4. 配图资源自动同步

将图片放到 `docx/media/` 下任意子目录（跳过 `_` 或 `.` 开头的文件/目录）：
- `.png` / `.jpg` / `.jpeg` 自动压缩为 `.webp`（最大宽 `960px`，质量 `84`）
- `.webp` / `.gif` / `.svg` 直接复制到 `web/public/docs-media/`
- Markdown 中使用相对路径（如 `media/USAGE/foo.webp` 或 `docx/media/guides/bar.png`）即可自动重写

## 5. GitHub Releases 双语更新日志

下载页（`/download/`、`/en/download/` 与历史页）会实时请求 GitHub Releases API 同步最新版本、附件大小与更新日志，并内置以下双语解析规则：

- **推荐写法**：在 GitHub Release 正文中使用双语标题分段（或 `<!-- lang:zh -->` / `<!-- lang:en -->` 注释标记），中英文下载页会自动只显示对应语言：
  ```markdown
  ## 中文
  - **新功能**：...

  ## English
  - **New**: ...
  ```
- **单语言发布**：若 Release 正文仅有中文，英文页会优先匹配 `docx/changelog.en.md` 中相同版本（如 `## v1.0.0`）的英文翻译；尚未收录的新版本会立即显示 GitHub 最新原文并附带简短提示。

## 6. Cloudflare Pages 监听路径

在 Cloudflare Pages 的 **Build watch paths (Include)** 中填写以下通配符规则（`*` 可跨多级目录匹配）：
- `README.md`
- `README_EN.md`
- `docx/*`
- `web/*`
