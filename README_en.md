# YueShu Reader

| Language | Doc |
| --- | --- |
| [简体中文](README.md) | Chinese |
| [English](README_en.md) | Current doc |
| [Español](README_es.md) | Spanish |
| [日本語](README_ja.md) | Japanese |
| [한국어](README_ko.md) | Korean |
| [Français](README_fr.md) | French |

A local-first, multi-format reader implemented independently across three platforms from a shared design:

| Platform | Stack | Directory | Version |
| --- | --- | --- | --- |
| Android | Kotlin + Jetpack Compose + Room | `android/` | v3.2.0 |
| Windows Desktop (64-bit) | Electron + native JS | `desktop/` | v3.2.0 |
| Windows Desktop (32-bit) | Same, separate installer | `desktop/` | v3.2.0 (32-bit) |
| Web portable | Same, separate branch | `web/` | v1.9.4 (no longer developed) |

The two desktop builds share one codebase and have identical features, differing only in runtime architecture; they use **separate AppIds and install directories, so both can be installed and updated in parallel**.

Supports EPUB (custom parser), PDF, TXT, MD; bookshelf / booklists (a book can belong to several lists, with cover / note / manual order) / bookmarks / notes / table of contents, six reading background themes, RSS subscriptions with multi-category collections (cover / note / order; manual / open-and-refresh / daily scheduled), AI translation, text-to-speech, study reminders and reading badges.

## Download

Installers for all platforms are on the [Releases](https://github.com/UbearILie/yueshu-reader/releases) page:

- `YueShuReader-Desktop-v3.2.0-Setup.exe`: Windows installer (64-bit, recommended)
- `YueShuReader-Desktop-v3.2.0-Setup-x86.exe`: Windows installer (32-bit, for 32-bit systems or older machines; coexists with the 64-bit build)
- `YueShuReader-Android-v3.2.0.apk`: Android installer
- `YueShuReader-Web-v1.9.4-portable.zip`: web portable build (no longer developed), unzip and open with Chrome / Edge

> The two desktop builds install into different directories ("YueShu Reader" and "YueShu Reader 32-bit"), so they don't overwrite each other and keep data separate. If unsure of your system architecture, install the 32-bit build — it also runs fine on 64-bit Windows.

## Directory structure

```
android/   Gradle project (app/src holds all Kotlin sources and resources)
desktop/   Electron main process + renderer (src/ has index.html / js / res / vendor)
web/       Portable renderer and launcher, with its own CSP and injection logic
```

All three platforms share the same parsing approach, with interactions rebuilt per platform. Android and desktop both use the Windows Phone 8/10 Metro style: large Pivot titles (Bookshelf / Feed / Settings), full-bleed live tiles with cover and headline images (Flip / Cycle, toggleable in Settings), flat square corners, no shadows, and a single accent colour from the 20-colour WP palette; desktop adds a command palette and focus reading.

## Build

**Android**: JDK 17, Android SDK (minSdk 26 / targetSdk 35), Gradle 8.9. Copy `android/local.properties.example` to `android/local.properties` and set `sdk.dir`, or use the `ANDROID_HOME` environment variable, then run `./gradlew assembleRelease`. The repo uses a Tencent Cloud Maven mirror for faster dependency resolution.

**Desktop / Web**: Electron 33; run `npm install` under `desktop/`. Desktop requires Windows (tray, startup, `app://local` protocol).

## Signing & credentials (important)

Release signing is configured in `android/app/build.gradle.kts`. The keystore `android/keystore/reader.jks` is **not** in the repo and is maintained locally; the password has also been moved out of the build script and is read from environment variables or `android/local.properties` (see `android/local.properties.example`). Without the keystore, the password alone cannot produce an APK that overwrites an existing install.

> To build a release yourself, provide your own keystore and set the `READER_STORE_PASSWORD` / `READER_KEY_PASSWORD` environment variables, or put `reader.storePassword` / `reader.keyPassword` in `android/local.properties`. Existing APKs are signed with the same key; changing the key prevents users from upgrading over the current install.

## Data

User data (book files, covers, `library.json`, bookmarks, notes, RSS articles, translation and TTS caches) all live in each platform's data directory and are **never** version-controlled. The desktop `library.json` top-level structure stays stable; new preferences go to localStorage / lightweight separate storage.

## Other

- Preset feeds are just a set of public RSS / Atom URLs — no accounts, keys or user behavior data.
- Distribution packages (APK / Windows installers / web portable zip) are Release assets or kept locally, not written into Git history.
- This repo contains only source and build configuration — no design proposals, work logs or internal docs.

## License

MIT
