# Release Notes

[简体中文](changelog.md) · [Home](../README_EN.md) · [Usage Guide](usage.en.md) · [FAQ](faq.en.md) · [Changelog](build-log.en.md)

This page highlights formal releases. For technical code changes per release, see the [Changelog](build-log.en.md).

## V1.1.0

This release introduces per-state frame rate control, Chinese/English bilingual support, a redesigned UI with progressive blur, and major improvements to orientation and fullscreen transitions. Because this release updates the system kernel, save your work and reboot after upgrading from V1.0.0.

- **Per-state frame rate & performance control**: Added the **Frame rate & performance** screen with **Smooth**, **Balanced**, and **Battery** presets, plus per-state caps (`10–144 fps` or **Auto** to follow the system refresh rate) for focused, unfocused, and mini windows. Prefers OS UID-level frame rate overrides while exempting apps on the main display, falls back to window frame pacing when unavailable, and clears limits on fullscreen or close.
- **Bilingual UI & language switching**: Full Simplified Chinese and English support across the app UI, gesture prompts, and floating-window menus, with an in-app **Language** setting under **Appearance** (**Follow system**, **简体中文**, **English**) that applies immediately.
- **Orientation & fullscreen transition improvements**: Rewrote window rotation and fullscreen expansion transitions to improve rotation sync, first-frame handoff, and status bar handling during landscape swipe-up and fullscreen restore—reducing white flashes, letterboxing, corner jumps, and ghosted titles.
- **UI & live blur redesign**: Reorganized the home screen and settings pages; integrated real-time progressive blur with smooth enter/exit transitions and automatic fallback under Battery Saver or reduced transparency.
- **Decoupled app & kernel versioning**: Tracks app build numbers independently from the running kernel build so future app-only updates no longer require a reboot.
- **Performance & overhead optimizations**: Freezes system task-stack tracking when no floating windows are active to reduce idle overhead; adds VSync frame synchronization and texture frame pacing (zero extra callbacks for static windows), coalesces repeated layout updates during frame-rate transitions and edge-handle drags, and optimizes module resource usage to reduce CPU, GPU, and memory overhead.
- **Stability improvements**: Refactored the companion app, window runtime, and `window-core` module structure.
- **Official website launched**: Launched the [MiniWindow official website](https://miniwindow.jiushuin.com) with a bilingual showcase, full-text searchable documentation center, and version download center.

## V1.0.0

Welcome to MiniWindow—the first formal release. Please report any issues through GitHub Issues.

- **Multi-window floating engine**: Pairs isolated virtual displays with Xposed framework integration to support fullscreen, floating windows, mini windows, and concurrent multitasking without reloading app state during display migration.
- **Multiple launch entries**: Supports seamless swipe-up-and-hold on Launcher3 / Pixel Launcher, plus an optional global sidebar, Quick Settings tile, notification bridge, and external Open API.
- **Global sidebar & app picker**: Matches the main app's Material 3 Expressive styling, with left/right docking, saved opacity and handle position, live search, an A–Z index rail with scrub bubble, favorite app sorting, and cloned app support.
- **Notification bridge**: Adds an **Open in window** action to notifications from selected apps and restores source app icons on forwarded notifications on Android 16.
- **Smooth controls & animations**: Dragging, dual-corner resizing, mini-window switching, top-edge fullscreen expansion, bottom-edge dismiss to background, and edge docking are all driven by GPU transforms. Mini windows stagger automatically and collapse into a shared edge handle supporting single restore or expand all.
- **Display & input adaptation**: Configurable portrait/landscape/mini ratios, concurrent window limit, custom window DPI, backdrop dim, rotation lock, focused-window edge back interception, and soft-keyboard inset mapping.
