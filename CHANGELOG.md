# Changelog

## v0.1.0 — 2026-12-30

First release.

- Library of per-title folders with chapter count, size, and last-read chapter.
- Rolling background prefetch of the next chapters while reading
  (configurable 0–20, default 5), with a visible download status bar and
  queue dropdown (pause/resume).
- Chapters saved as `.mht` archives; Next/Prev navigation works offline
  through downloaded chapters.
- Manual Cloudflare verification in the visible reader; the download queue
  pauses and resumes around it.
- Settings: chapters ahead, Wi-Fi-only downloads, delete chapters behind
  you, desktop user agent.
- Decimal chapter numbers and suffixed title slugs handled.
