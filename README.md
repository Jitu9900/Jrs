# JRS Learning — Native Android course app

A native Kotlin Android app for the JRS course TXT catalogue.

## Current app experience
- Redesigned home screen with a gradient hero panel, quick-access tiles, and course cards.
- TXT arrow paths are parsed as real nested folders. `Home` is ignored; each arrow-separated segment becomes a folder level.
- Folder depth is unlimited: open elective → subject → unit → lesson-folder, or any other nesting in the TXT path.
- The final folder contains the lesson title, with its video and PDF paired as separate actions when their titles match.
- Video and PDF actions are shown beside each other; direct MP4 and PDF files can be downloaded.
- Immersive, full-width PDF viewer with no oversized title header.
- Fullscreen Media3 video player with aspect-fit rendering to avoid cropping when the phone rotates.
- Downloads screen for saved PDFs and direct MP4 files.

## Course data
The app reads `https://api.github.com/repos/Jitu9900/courses-txt/contents` and downloads each TXT file. A line such as:

```text
[Home → 🔥New Live Lecture (2024-27) → Open Elective → ROBOTICS → UNIT-03] L03 U03 Robotics Basic : https://example/video.m3u8
```

creates the folder path `🔥New Live Lecture (2024-27) / Open Elective / ROBOTICS / UNIT-03`. The lesson title remains `L03 U03 Robotics Basic`. `Home` is only a root marker and is not shown as a folder.

Supported media URL types: PDF, MP4, HLS M3U8, and DASH MPD. HLS/DASH streams play online. The current simple offline-save action only downloads direct MP4 files; it deliberately does not save an M3U8/MPD manifest as if it were a complete video.

## Build
- Android Studio with Android SDK Platform 34 and JDK 17.
- Open this project, sync Gradle, then Build → Build APK(s).
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.
- GitHub Actions builds a release APK on every push to `main` and uploads it as `jrs-learning-release-apk`.

The release build currently uses debug signing for test installation. Configure a private release keystore before public store distribution.

## Network notes
The app sends the configured User-Agent and Referer headers and reuses an `edge-cache-token` when it is present in course links. HTTP 403, expired signed URLs, or CDN authorization failures must be fixed by providing valid URLs or authorized headers/tokens from the source server; a viewer cannot bypass server access controls.
