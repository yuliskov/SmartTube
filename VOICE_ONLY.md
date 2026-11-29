# SmartTube Voice: voice-only (music removed) mode

This fork adds a **Voice only** mode to SmartTube's own player. The AI model (the Spleeter 2-stem vocals model, fp32 ONNX, run directly on ONNX Runtime) runs on the TV or phone itself. No server or computer is needed.

## Build

```bash
./scripts/fetch-voice-only.sh          # ONNX Runtime lib + headers + model, sha256-checked
./gradlew :smarttubetv:assembleStfdroidDebug
```

The APKs are written to `smarttubetv/build/outputs/apk/stfdroid/debug/`. Use `armeabi-v7a` for Chromecast with Google TV and most TV boxes, and `arm64-v8a` for phones. The app installs as **SmartTube Voice** (`app.smarttube.voice`) next to the normal SmartTube.

## Use

- Turn it on or off in **Settings → Player → Voice only (remove music)**. The same switch is in the player's **HQ** menu, and the **red** remote button toggles it too, if your remote has one. All three change the same setting.
- It is on by default only when the build includes the AI model. A build made without `scripts/fetch-voice-only.sh` behaves like stock SmartTube, and the switch says the feature isn't available.
- When you open a video, the first clean audio is ready after about 5–10 s. Until then the video is paused. After that the AI stays ahead of playback.

## How it works

- `common/.../voiceonly/VoiceOnlyController.kt` is a `PlayerEventListener`.
  - It mutes SmartTube's player and plays the vocal stem in a second ExoPlayer.
  - That second player is kept in sync with the video (resync when drift is over 120 ms) and matches the playback speed.
  - Volume changes are forwarded to the vocal player.
- `VoiceEngine.kt` splits the audio into chunks of about 11 s, each with 0.5 s of context, so that every window fits exactly one Spleeter block (512 STFT frames). The model works on whole blocks, so a longer window would waste most of a block.
  - The chunk under the playhead is cleaned first, and the next one is decoded while the AI works.
  - Cleaned chunks are stored as WAV files in the cache, for the current and previous video only.
- Audio source: the adaptive audio URL. When YouTube serves the adaptive formats over SABR only, it falls back to the audio track of the progressive itag 18 stream.
- `common/src/main/cpp/hm_vocals.c` does the STFT, runs only the **vocals** model and builds the mask s²/(s²+(1−s)²) from its sigmoid s, standing in for the accompaniment model (its sigmoid is close to 1−s). That halves the work and the memory compared with sherpa-onnx's two-model Spleeter; the output is about 19–21 dB from the two-model result, and very little of the difference is music. `hm_sep.c` is the JNI bridge.
- Speed on a Chromecast with Google TV: about 2.8× real time while the video plays (an 11 s piece takes about 3.7 s), using about 130 MB of native memory.

Limits: Spleeter keeps all vocals, including singing. Live streams are not supported.
