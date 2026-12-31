# Changelog

## v0.4.0 — 2026-12-31

Storage folder option and importing saved pages, confirmed working
on-device. Now MIT-licensed.

- Add files: select several saved pages at once.
- Add folder: pick a folder; pages in it are grouped by title, subfolders
  are not scanned.
- Extensionless saved pages are recognized by content and saved as `.mht`.
- Move or Copy is chosen on each import; duplicate chapters are skipped and
  their originals kept.
- Settings gains "Change folder and move files" to relocate the library
  (needs enough free space for a second copy during the move).
- Adds all-files access permission for importing and custom folders.

## v0.3.0 — 2026-12-31

Downloaded-chapter list and safer offline navigation, confirmed working
on-device.

- Next button is greyed out when there is no next chapter, or when offline
  and it is not downloaded. Tapping the site's own link to such a page keeps
  you where you are instead of landing on "webpage not available".
- New List button in the reader shows every downloaded chapter, so you can
  jump straight to one instead of tapping Prev repeatedly.
- Prev/Next fall back to the nearest downloaded chapter when a page has no
  link, instead of reporting "no previous chapter link found".

## v0.2.0 — 2026-12-31

Cloudflare and navigation fixes, confirmed working on-device.

- Fixed blank page / no load after Cloudflare verification: URLs keep their
  trailing slash, the Cloudflare frame is no longer treated as an opened
  page, and `about:blank` / `about:srcdoc` (needed by Turnstile) are allowed.
- Folders are named after the title and created only after a page loads.
- Reader title has its own row; new Paste button; URL box keyboard type fixed.
- "Reset site check" (status bar dropdown) clears cookies and cache when
  verification is stuck. Downloads are kept.
- Desktop user agent option removed (it can break verification).
- Empty folders left by v0.1.0 are deleted on first launch.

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
