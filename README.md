# Douyin Downloader

Douyin downloader for Android.

## Features

### Downloads

- **Videos** in Original, 4K, 2K, 1080p or 720p
- **Image posts** saved frame by frame
- **Live photos** saved as image + video, image only, or video only
- **Mixed posts** with images, live photos and videos in one post
- **Covers** and **captions** (TXT or Markdown)
- Pick individual frames of an image post before downloading

### Adding links

- Paste a share link or full work link on the home screen, or tap the clipboard button
- Links copied to the clipboard are detected when the app opens and downloaded right away with the default settings (can be turned off to show the download card instead)
- Share from Douyin to **Douyin Downloader** to open the download card
- Share from Douyin to the **direct download** target of Douyin Downloader to download in the background without opening the app
- Several links in one share are added together

### Queue

- Filters: All, Downloading, Done, Failed
- Live progress with size and speed
- Pause, resume, retry, cancel
- Search by title, author or status
- One record per work; a work that is already downloaded is not added again
- Task details: time, contents, quality, size, resolution, codec and link
- Saved files open in your video player or gallery

### Storage

- One fixed folder for everything, `Download/Douyin` by default; any other path can be set in Settings
- A `.nomedia` file in that folder keeps galleries and other apps from indexing it
- File names from `{date}`, `{author}`, `{title}` and `{id}`; default `{date}_{author}_{title}`
- When a name is already taken, the work ID is appended
- Folders per author or per work
- Skip files that are already saved (on by default)
- A work that is already downloaded is recognised from its resolved work ID, whichever share link it came from, and is not downloaded again
- Optionally set the file date to the work's publish date

### Network

- HTTP or SOCKS5 proxy (off by default), optionally for media downloads too
- Request timeout and retries
- Wi-Fi only mode
- Douyin web login; optionally send the web session cookies with requests

### App

- Light, dark, or follow system
- Download notifications
- Keep the screen on while downloading
- Export download records as CSV or JSON
- Check for updates from GitHub Releases

## Requirements

Android 10 or later.

## Install

1. Download the latest APK from [Releases](https://github.com/MerceMay/DouyinDownloader/releases).
2. Open it on your phone and allow installs from this source.
3. On first launch, allow **All files access** so the app can write to the save folder.
4. Allow unrestricted battery use so downloads continue with the screen off. It can also be set later in **Settings**.

## Saved files

| Content | Name |
|---|---|
| Video | `<name>.mp4` |
| Image post frame | `<name>_N.jpg` |
| Live photo frame | `<name>_N.jpg` + `<name>_N.mp4` |
| Cover | `<name>_cover.jpg` |
| Caption | `<name>.txt` / `<name>.md` |

All files go into the save folder. `<name>` follows the file name template.

## Build

Requirements: JDK 17 or later, Android SDK 36, Gradle 9.

```sh
gradle :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`.

To build a signed release, add these to `~/.gradle/gradle.properties`:

```properties
DOUYIN_DOWNLOADER_STORE_FILE=/path/to/release.jks
DOUYIN_DOWNLOADER_STORE_PASSWORD=...
DOUYIN_DOWNLOADER_KEY_ALIAS=...
DOUYIN_DOWNLOADER_KEY_PASSWORD=...
```

```sh
gradle :app:assembleRelease
```

## Disclaimer

For personal use only. Respect the Douyin terms of service and creators' copyright.
