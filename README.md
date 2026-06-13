# YouTube Insight Builder

A tiny macOS GUI for turning a pasted YouTube URL into editing and research assets:

- Download available YouTube subtitles.
- Download audio for DaVinci Resolve or Whisper.
- Optionally download an MP4.
- Optionally run local Whisper transcription if the `whisper` CLI is installed.
- Generate a Markdown insights file with summary bullets, rough chapters, pull quotes, timestamps, and an AI refinement prompt.

Build it:

```sh
./build_resolve_clip_downloader.sh
```

Run it:

```sh
./ResolveClipDownloader
```

Or double-click `YouTube Insight Builder.app` in Finder.

Paste a URL, choose a folder, pick the actions you want, and click Run. The app remembers the last folder you selected.

For DaVinci Resolve subtitles: download audio, import the audio into Resolve, use `Timeline > Create Subtitles from Audio`, export an SRT into the same output folder, then run the notes step again.

Dependencies:

```sh
brew install yt-dlp ffmpeg
```

Optional local transcription:

```sh
pipx install openai-whisper
```
