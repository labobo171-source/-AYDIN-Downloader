# AYDIN Downloader

Standalone Android download manager with a neon-inspired Jetpack Compose interface.

## Current implementation
- Native Android DownloadManager integration for HTTP/HTTPS file URLs.
- Queue/status list with progress, speed-independent status, retry and remove actions.
- In-app WebView browser with download-link interception.
- Share a URL from another app to AYDIN Downloader.
- Saves files in the public Downloads/AYDIN folder.
- GitHub Actions builds a debug APK on every push to `main`.

## Build
Requires JDK 17, Android SDK 35 and Gradle 8.11.1.

```bash
gradle assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Notes
The first build uses Android's native DownloadManager, which handles background transfers and network interruptions where the source server supports resuming. Pause/resume controls and segmented multi-connection downloading are not yet implemented. Protected streaming services, DRM content and access controls are not bypassed; downloads are limited to direct links the user is authorized to save.
