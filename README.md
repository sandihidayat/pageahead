# PageAhead

Offline-first chapter reader for Android. Paste or share a title/chapter URL;
a folder is created per title in the library, the next chapters download in
the background while you read, and the site's own Next/Prev buttons keep
working offline through the downloaded chapters.

## Features

- **Library of title folders** — chapter count, folder size, last-read
  chapter; long-press to rename or delete.
- **Rolling prefetch** — keeps a configurable number of chapters ahead
  (0–20, default 5). Opening the next chapter queues one more download.
- **Visible download status** — a status bar shows the chapter and image
  progress (`Downloading chapter 26 · 42/68 images · 3/5 ahead`); tap it for
  the queue dropdown with pause/resume.
- **Offline navigation** — chapters are saved as `.mht` web archives and
  link taps are intercepted, so Next/Prev open the downloaded copies with
  no connection.
- **Manual Cloudflare verification** — reader and downloader are WebViews
  sharing cookies. When a challenge appears, downloads pause, you complete
  verification in the visible reader, and the queue resumes. No automated
  challenge solving.
- **Settings** — chapters ahead, Wi-Fi-only downloads, delete chapters
  behind you, desktop user agent.
- Decimal chapters (e.g. 24.5) and title slugs with random suffixes are
  handled; folder names come from the page title.

## How it works

The reader is a WebView. A second, hidden WebView follows the Next-link
chain, forces lazy-loaded images to load, waits until they complete, and
saves each chapter with `WebView.saveWebArchive`. An `index.json` per title
folder maps chapter URLs to archive files, which is what lets link taps
resolve to local copies offline.

Downloads run while the app is in the foreground; closing the app pauses
them and they resume on return. There is no background service.
Permissions: `INTERNET` and `ACCESS_NETWORK_STATE` only.

Downloaded chapters live in
`Android/data/app.pageahead/files/library/<title>/` and are removed if the
app is uninstalled.

## Build

Framework-only Java, no Gradle. Requires JDK 17 and Android SDK build-tools
34 in `~/workspace/android-dev/` (see `build.sh` for the expected layout).

```sh
python3 tools/make_icon.py   # generate launcher icons (needs Pillow)
./build.sh                   # aapt2 + javac + d8 + zipalign + apksigner
```

Package `app.pageahead`, minSdk 26, targetSdk 34.
