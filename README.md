# TV Link

Our own way to use the Rangs TV (Android 9, 1 GB RAM) from phones and computers, in place of the TV's built-in casting app.

- **tv/**: the TV app. Small, starts with the TV, plays with libVLC (1080p at most). Runs a small server on port 8770: the phone app, the web page for computers (`tv/src/main/assets/index.html`), remote control, live view of the TV screen, phone and computer screen sharing, subtitles (OpenSubtitles search, files next to videos), slideshows with music.
- **phone/**: the Android phone app. Videos, photos, music, queue, remote.

Away from home, the phone and computers reach the TV through the home network's own VPN: nothing extra in the apps.

## Build

```
./gradlew :tv:assembleRelease :phone:assembleRelease
```

Release builds are signed with the key in `signing/` (not in this repository: keep a backup of it, or updates cannot be installed over the apps).

## Versions

1.4.x for bug fixes and small improvements, 1.5, 1.6… for new features, 2.0 for something major.
