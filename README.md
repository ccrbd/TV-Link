# TV Link

Use an Android TV from your phone and your computer: play the phone's videos, photos and music on the TV, keep a queue, use the phone as a remote, see and touch the TV screen, share the phone or computer screen, browse a home or ISP file server with posters, watch live TV channels, and play one chosen YouTube or Facebook video by sharing its link (in the site's own embedded player, with no way from it to other videos).

It was made for a Rangs TV (Android 9, 1 GB RAM) whose built-in casting app was poor, so the TV app is small and light. It should work on other Android TVs and TV boxes with Android 7 or later.

## Parts

- **tv/**: the TV app. Starts with the TV and runs in the background. Plays with libVLC (1080p at most). Runs a small server on port 8770 for the phone app and the web page.
- **phone/**: the Android phone app (Android 8 or later): videos, photos, music, queue, remote, library, live TV, screen sharing, subtitles.
- **Web page for computers**: open `http://<TV address>:8770/` in a browser. Play files from the computer, the remote, the queue, the library, the TV screen and sharing the computer screen. It is `tv/src/main/assets/index.html`.

## Features

- Phones and computers pair with a 6-digit code shown on the TV. Nothing works without pairing.
- Video files play straight from the phone or computer; nothing is copied to the TV first. Links to videos and live streams (M3U8) work too.
- Subtitles: files next to the video, files you pick, or an OpenSubtitles search (with your own free OpenSubtitles account), from the phone or on the TV while the video plays (Down on the remote).
- With the TV remote alone: browse the library and live TV, search, play, choose subtitles and sound.
- Library: folders on an HTTP file server (h5ai and plain index pages), with poster, story and rating from TMDB (with your own free TMDB key), continue watching and favourites. The film sites dflix and Circle FTP of internet providers in Bangladesh can be browsed as posters, with search and filters; they work only on networks those providers reach.
- Sites the router's DNS does not know are looked up with a public DNS, and played through the TV app.
- Live TV: M3U channel lists from a link or a file; channels that do not work are checked and set aside. A sample Bangladesh list is built in.
- Remote: arrows and typing need the TV Link keyboard switched on in the TV's settings once. If the TV switches it off again, "Turn on" on the remote page of the phone or computer brings it back. Volume, the TV screen and touching it work without it. On the phone the TV screen can fill the phone sideways, to touch it anywhere, with a joystick for the arrows that can be moved.
- Updates: the phone app or web page can send a new TV app to the TV.

Away from home, reach the TV through your home network's VPN; the apps need nothing extra.

## Build

Needs JDK 17 and the Android SDK.

```
./gradlew :tv:assembleDebug :phone:assembleDebug
```

Release builds (`assembleRelease`) are signed with a key in `signing/` (`tvlink.jks` and `signing.properties` with `password=`). That folder is not in this repository: make your own key. Keep a backup of it, or later updates cannot be installed over the apps.

## Versions

1.8.x for fixes and small improvements, 1.9, 1.10… for new features, 2.0 for something major.

## License

MIT, see [LICENSE](LICENSE). The libraries it uses (libVLC, NanoHTTPD, OkHttp, AndroidX, Media3) keep their own licenses. The channel lists only link to streams and pages that their broadcasters publish.
