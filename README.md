# Douyin Downloader

Douyin downloader for Android.

## Features

### Downloads

- **Videos** in Original, 4K, 2K, 1080p or 720p; the motion clips of live photos get their original too
- Optional fallback to the best ordinary tier when the original cannot be fetched (on by default)
- **Image posts** saved frame by frame
- **Live photos** saved as image + video, image only, video only, or merged into one motion photo (OPPO/OnePlus, Xiaomi, Samsung, vivo, Huawei, Google)
- **Mixed posts** with images, live photos and videos in one post
- **Covers** and **captions** (TXT or Markdown)
- Pick individual frames of an image post before downloading
- Change the options of a saved work and download only the picked frames again

### Adding links

- Paste a share link or full work link on the home screen, or tap the clipboard button
- Links copied to the clipboard are detected when the app opens and downloaded right away with the default settings (it can show the download card instead, or not read the clipboard at all)
- Share from Douyin to **Douyin Downloader** to open the download card
- Share from Douyin to the **direct download** target of Douyin Downloader to download in the background without opening the app
- Several links in one share are added together

### Queue

- Filters: All, Downloading, Done, Failed
- Live progress with size and speed
- Pause, resume, retry, cancel
- Search by title, author or status
- Delete picked files of a work: from the record only, or from the phone too
- Finished works are sorted by their latest download
- One record per work; a work that is already downloaded is not added again
- Works whose files are gone are marked, and can be downloaded again all at once, paused or cancelled
- Every file of a work is previewed on its details card with its kind, resolution and size; tapping one shows Android's open-with dialog
- From the card, jump to the author profile or the work in the Douyin app; long-press to copy the full work link
- Work links open in the Douyin app; the built-in web view is used only to sign in

### Storage

- One fixed folder for everything, `Download/Douyin` by default; any other path can be set in Settings
- A switch hides the save folder from galleries and other apps
- Saved files can follow a change of the save folder, folder layout or file names (on by default)
- File names from `{author}`, `{author_id}`, `{title}` and `{id}`; default `{author}_{title}`
- When a name is already taken, the work ID is appended
- Optional folders per author and/or work (on by default), named by their permanent numeric IDs, or by name plus ID
- A failed download is retried automatically
- Simple file names (letters and digits only, on by default), or keep emoji and punctuation
- Skip files that are already saved (on by default)
- A work that is already downloaded is recognised from its resolved work ID, whichever share link it came from, and is not downloaded again
- Optionally set the file date to the work's publish date

### Network

- HTTP or SOCKS5 proxy (off by default), optionally for media downloads too
- Request timeout and retries
- Wi-Fi only mode
- Sign in by importing cookies from a desktop browser (Cookie header, cURL command, cookies.txt or extension JSON, pasted or from a file) or through the web page; the account is verified, and cookies are sent to Douyin only

### App

- Light, dark, or follow system
- Download notifications
- Keep the screen on while downloading
- Export download records as CSV or JSON, and import them again
- Export a diagnostic log for bug reports (kept for 7 days, up to 200 KB, no cookies)
- Check for updates from GitHub Releases

## Requirements

Android 10 or later.

## Install

> Version 0.15.0 is signed with a new key and cannot be installed over 0.14.0. Export your records in the old version
> (Settings), uninstall it, install 0.15.0 and import them. Downloaded files stay on the phone.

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

## License

GNU AGPL-3.0, see [LICENSE](LICENSE). The motion photo writer is adapted from
[XHS_Downloader_Android](https://github.com/NEORUAA/XHS_Downloader_Android) by NEORUAA.

## Disclaimer

For personal use only. Respect the Douyin terms of service and creators' copyright.
