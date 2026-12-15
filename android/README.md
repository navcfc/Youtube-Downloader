# YouTube Insight Builder for Android

Android port of the macOS / Windows app. Paste a link (or **Share** it from the YouTube app) and choose:

- **Download MP4** – 1080p H.264 by default, 720p or best-available optional.
- **Download subtitles** – English/Arabic first, then any language; converted to SRT.
- **Download audio (M4A)**.
- **Generate summary, chapters, quotes, timestamps** – the same Markdown insights file as the desktop app, built from the subtitles (subtitles are fetched automatically when this is on).
- **Clip (optional)** – start/end as `90`, `1:30`, `1:02:03` or `1m30s`.
  - *Fast*: downloads the full file once (cached 7 days), then trims a frame-accurate clip with ffmpeg on the phone.
  - *Stream range only*: ffmpeg reads just the range from YouTube; slower.

Everything is saved to **Download/YouTube Insight Builder**. Downloads keep running with the screen off (progress shows in a notification).

## Differences from the desktop app

- **No Whisper.** Phones can't run it usefully. If a video has no subtitles, the app saves the audio (if selected) and writes `transcript-fallback-instructions.md`; transcribe on the desktop app or in Resolve.
- **Cookies.** Instead of reading a desktop browser, tap **Sign in to YouTube** (an in-app web sign-in) or **Import cookies.txt**. Only needed if YouTube says *Sign in to confirm you're not a bot*.
- **yt-dlp updates** itself once a day (or tap **Update yt-dlp**). If downloads start failing with 403 / "challenge" errors, update first.

## Build

GitHub Actions (`.github/workflows/android.yml`) builds on every push to `android/` and publishes the APKs as the **android-latest** release. Most phones want the `arm64-v8a` APK; `universal` works everywhere but is bigger.

Signing: set repo secrets `ANDROID_KEYSTORE_B64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. Keep the same keystore so new builds install over old ones. Without the secrets the APK is debug-signed (works, but each build may need an uninstall first).

Local build: open `android/` in Android Studio, or run `./gradlew assembleRelease`.

Built on [youtubedl-android](https://github.com/JunkFood02/youtubedl-android) (yt-dlp + Python + ffmpeg packaged for Android). Requires Android 10+.
