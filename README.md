<!--
Changelog
0.4.0  Storage folder with file moving; import of MHTML pages.
0.3.0  Downloaded-chapter list, Next disabled when unavailable, offline taps stay put.
0.2.0  Cloudflare and navigation fixes, title-named folders, layout, Reset site check.
0.1.0  First release.
-->
# PageAhead

Offline-first chapter reader for Android. Paste or share a title/chapter URL;
a folder named after the title is created once the page loads in the library, the next chapters download in
the background while you read (configurable count, default 5), and the site's
own Next/Prev buttons keep working offline through downloaded chapters.

- Reader and downloader are both WebViews sharing cookies, so a Cloudflare
  challenge is completed manually in the visible reader; the download queue
  pauses and resumes around it. No automated challenge solving.
- Chapters are saved as `.mht` web archives, one per chapter, in the app's
  library folder (`Android/data/app.pageahead/files/library/<title name>/`),
  with `meta.json` / `index.json` mapping URLs to files.
- "Add files" (multi-select) and "Add folder" import saved MHTML pages,
  with or without an extension, grouped by title and chapter. Move or copy.
- Settings can change the storage folder; title folders are moved there.
- "List" in the reader shows every downloaded chapter; tap one to jump to it.
- Download status bar shows the chapter and image progress; tap it for the
  queue dropdown and pause/resume.
- Settings: chapters ahead (0 to 20), Wi-Fi-only downloads, delete chapters
  behind you.
- "Reset site check" (status bar dropdown) clears cookies and cache when a
  verification is stuck. Downloads are kept.
- Downloads run while the app is in the foreground; closing the app pauses
  them and they resume on return. No background service.
- Permissions: INTERNET, ACCESS_NETWORK_STATE, and file access (asked only
  for a chosen storage folder or "Add folder").

Build: run `python3 tools/make_icon.py` once to generate launcher icons
(the source archive already includes them), then `./build.sh` — manual
aapt2 + javac + d8 pipeline, no Gradle.
Package: `app.pageahead`, minSdk 26, targetSdk 34.

## License

MIT — see [LICENSE](LICENSE).
