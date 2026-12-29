# IRL Stream (Android)

An Android IRL streaming app modeled on Moblin for iOS.

## Download

Get the APK from the [latest release](https://github.com/Roamery/irlstream/releases/latest), open it on your
phone and allow your browser to install apps when Android asks. It needs Android 8.0 or newer and has so far
only been tested on a Pixel 10 Pro.

## What works in this version

- Camera + microphone → H.264 or H.265 + AAC (hardware MediaCodec, via RootEncoder)
- `rtmp://` / `rtmps://` → Twitch, YouTube, Kick
- `srt://` → OBS (Media Source with an `srt://` listener URL) or any SRT receiver
- `srtla://` → SRTLA bonding over cellular + Wi-Fi + Ethernet at the same time (BELABOX cloud,
  or a self-hosted srtla receiver)
- Adaptive bitrate (Moblin's algorithm for SRT/SRTLA, RootEncoder's for RTMP)
- Automatic reconnect, live stats per link, mute, torch, front/back camera, saved stream profiles
- External cameras over the built-in RTMP server (DJI Osmo Action 4, GoPro, drones, OBS), several
  at once, each with its own stream key; DJI cameras can be started over Bluetooth
- Camera sync: delays the phone camera and mic to line up with slower external cameras, with
  automatic sync by sound and a small undelayed picture for framing
- Scenes and widgets: phone or external camera as background, with layers for other cameras,
  clock, stats, text, images and browser sources (StreamElements/Streamlabs alerts)
- OBS-like scene editor: Scenes and Sources lists with show/hide, lock, reorder and undo; drag and
  pinch sources on the picture
- Blackout screen and muted-mic symbols shown in the stream; blackout can show black, a picture,
  GIF, video or another scene
- Audio level meters per source (phone mic and each camera) on the main screen
- Twitch chat with emotes (Twitch, BTTV, FFZ, 7TV), sending after signing in with Twitch
- Twitch viewer count while live (can be turned off in settings)
- Phone zoom picker in a column on the right of the screen
- Keeps streaming with the screen locked or the app in the background
- Settings export and import (stream keys and passwords are left out)

## Build

1. Install Android Studio (Ladybug or newer).
2. File → Open → select this folder. Let Gradle sync (it downloads the libraries).
3. Enable Developer options + USB debugging on your phone, plug it in, press Run.

## URL examples

| Target | URL |
|---|---|
| Twitch | `rtmp://live.twitch.tv/app/<stream key>` |
| YouTube | `rtmp://a.rtmp.youtube.com/live2/<stream key>` |
| Kick | `rtmps://<ingest>/app/<stream key>` (from Kick's dashboard) |
| OBS on your PC | `srt://<pc ip>:9000?streamid=phone`, in OBS a Media Source with `srt://0.0.0.0:9000?mode=listener` |
| BELABOX cloud | `srtla://<ingest host>:5000?streamid=<key>` |

For bonding, keep mobile data switched on while connected to Wi-Fi. The app asks Android
for both networks and spreads packets over them.

## Roadmap

1. Kick/YouTube chat and viewer count
2. Multistreaming

## License and credits

IRL Stream is released under the [MIT License](LICENSE).

- [Moblin](https://github.com/eerimoq/moblin) by Erik Moqvist (MIT): the app is modeled on it, and the SRTLA
  bonding, adaptive bitrate, RTMP ingest and DJI camera control are ported or adapted from it
- [RootEncoder](https://github.com/pedroSG94/RootEncoder) by pedroSG94 (Apache 2.0): camera, encoding, RTMP and SRT
- [Coil](https://github.com/coil-kt/coil) (Apache 2.0): chat emotes
- AndroidX and Jetpack Compose (Apache 2.0)

Full license texts: [THIRD_PARTY_NOTICES.txt](app/src/main/assets/THIRD_PARTY_NOTICES.txt)
