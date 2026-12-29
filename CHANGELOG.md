# Changelog

User-visible changes to IRL Stream, newest first, grouped by date.

## 2026-12-29

- Version 0.1.2 includes everything below dated 2026-12-29.
- Settings export no longer saves stream keys, Wi-Fi passwords or the secret parts of addresses. Importing keeps the ones already on the phone; older export files still import.
- Experimental: the app can open its own Wi-Fi network for DJI cameras, for phones whose hotspot the camera cannot join (Settings, DJI cameras).
- Fixed a DJI camera being restarted before it had time to send video when its start took more than 10 seconds.
- Fixed starting a DJI camera sometimes failing right after the Bluetooth connection ("not a supported DJI camera") and retrying.
- Fixed the address given to a DJI camera possibly being a mobile-data one that the camera cannot reach.
- Fixed SRT and SRTLA never connecting ("ICMP Port Unreachable").
- Fixed SRT and SRTLA not reconnecting after the network drops: the app now notices the server has gone quiet and connects again.

## 2026-12-26

- Version 0.1.1 is out, with everything below dated 2026-12-26 and the fixes from 2026-12-21.
- Camera sync now also delays the front camera box (and the back camera box over an external camera), so it matches the rest of the picture.
- Fixed blackout with "A scene" showing video when you switch or delete scenes during the blackout: the picture now stays black until you end the blackout.
- Fixed a likely crash in camera sync after closing and reopening the app.
- Fixed going live again after Stop in the notification running without the background service.
- Fixed a camera's sound staying silent after an audio decoding error.
- Fixed Twitch chat taking longer and longer to reconnect.
- Fixed GO LIVE getting stuck on connecting before the camera and microphone are allowed.

## 2026-12-21

- Fixed the real picture showing for a moment during blackout when muting or changing scenes.
- Fixed scenes and blackout disappearing from the stream after a reconnect with the phone locked or another app open.
- Fixed the stream turning upright after a reconnect with the phone locked or another app open.
- The button to start a DJI camera only shows in scenes that use the camera, or while it is running.
- The phone picture stays smooth while camera sync delays it.
- The app needs less processing power while live.
- The picture gets sharp again within a few seconds after a blackout or a still scene, without a burst of data.
- The "check the stream key" message now stays on screen.
- Large photos in scenes take less memory.
- IRL Stream can now be downloaded as an APK from GitHub, and is open source under the MIT License with full credits.

## 2026-12-19

- Added Front camera and Back camera as scene sources, so the front camera and one back camera can be on screen together. With both on, 5x switches the front camera off until you pick another zoom (the phone cannot run it with the telephoto lens).

## 2026-12-18

- Reworked the scene editor: separate Scenes and Sources lists with show/hide, lock, drag to reorder and undo.
- In the scene editor, drag a source on the picture to move it and pinch to resize it.

## 2026-12-14

- Added an app launcher icon.
- Fixed deleted or changed scenes coming back because the app made a new scene for every unused camera.
- Added the Twitch viewer count while live, also available as a stats layer item on the stream, with a setting to turn it off.
- Added camera sync (test): delays the phone picture and mic to match external cameras, can measure the delay by sound, and shows a small undelayed picture for framing.
- Fixed a black preview when opening the app again while it was already open.
- Added audio level meters for each source on the main screen.
- Fixed silent stream audio after switching from camera audio back to the mic while live.
- Moved the phone zoom picker to a column on the right.
- Added a choice of blackout screen: the symbol, your own picture, GIF or video, or one of your scenes. The app warns what a blackout scene still shows.

## 2026-12-12

- First version: RTMP, SRT and SRTLA streaming, external cameras over RTMP with DJI Bluetooth control, scenes, background streaming and Twitch chat with emotes.
- Added browser source layers for alert overlays and widgets.
- Added blackout and muted-mic symbols to the stream.
- Added settings export and import.
- Fixed the camera and microphone permission prompt disappearing on a fresh install.
- Fixed going live with a bad URL or failed encoder setup: the app now goes back offline and says why.
- Fixed an SRTLA crash when stopping.
