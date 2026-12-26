# Architecture

All paths are under `app/src/main/java/com/irlstream/app/`. Unless said otherwise, everything runs on the main thread;
callbacks from other threads are posted to it.

## Who owns what

`StreamController` is the wiring: it holds the settings, the RootEncoder stream and the preview, puts a scene on air
and connects the owners below. It outlives the Activity (`IrlStreamApp` keeps it).

| Owner | Owns |
|---|---|
| `live/LiveSession` | The connection from GO LIVE to END: RTMP, SRT and SRTLA, adaptive bitrate, reconnects, live statistics |
| `scene/ScenePicture` | What goes on air as GL filters: layers, clock and stats text, browser pages, blackout and mute cover |
| `scene/StatusCover` | The blackout and mute filters, and the user's blackout picture or video |
| `video/PhoneCameras` | The phone's cameras: which run, lens, zoom, torch |
| `video/VideoRouter` | Which surface each external camera's decoder renders into |
| `audio/PhoneMic` | The microphone, and when it may run for its level meter |
| `ExternalCameras` | One `CameraSlot` per camera (ingest pipeline, DJI control) and the RTMP server |
| `sync/CameraSync` | Each camera's lag, and the delays that line everything up |
| `chat/TwitchSession` | Chat, sign-in, viewer count |
| `SceneEdits` | Changes to the scene list, as plain functions of the settings |
| `SettingsStore` | The saved JSON form of the settings |
| `StreamService` | The foreground service that keeps the app alive in the background |

## States (`state/`)

- `Connection`: Offline, Connecting, Live, Retrying (RootEncoder retries the same attempt), WaitingToRestart.
  Everything that exists for one try lives in its attempt object, so news from an earlier try is dropped.
- `Blackout`: Off, Cover, OnScene. While a scene is used for blackout, any other scene going on air turns it into
  Cover before anything switches.
- `DjiReconnect`: Stopped, Running, SwitchedOff, GaveUp. A pure function of what the camera and the clock report;
  `CameraSlot` carries out the actions it returns.
- `BackgroundState`: Off, Running, StoppedByUser.

## Ordering rules

- A surface takes one producer: `VideoRouter` detaches every decoder that moves before it attaches any.
- A GL pipeline that (re)starts is empty: `ScenePicture.rebuild` runs right before every start, cover first. After a
  stop, `ScenePicture.glStopped` drops everything that drew into it.
- The blackout cover goes on before anything switches.
- `PhoneMic` is stopped before RootEncoder re-creates or takes over the audio source.
- With camera sync, everything the phone films is late by the same amount: the background (`DelayFilter`) and the
  phone cameras shown as boxes (`CameraLayerFilter.delayMs`), both through a `FrameRing`, and the mic.
- Two phone cameras run at once only when the back one isn't locked to a physical lens.

## Where a change goes

A new kind of layer: `Settings.kt`, `SettingsStore`, `ScenePicture.createFilter`, the editor in `ui/`. A new setting:
`Settings.kt` and `SettingsStore` (and `SettingsFormatTest`, which pins the saved format: old files must keep loading).

## Tests

`.\gradlew.bat testDebugUnitTest` covers the states, the saved format, scene edits, video routing, the jitter buffer's
clock, IRC parsing, calm bitrate, image scaling and sound alignment. The camera, GL, Bluetooth and network parts are
checked on a phone.
