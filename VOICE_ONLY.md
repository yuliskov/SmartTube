# SmartTube Voice: voice-only (music removed) mode

This fork adds a **Voice only** mode to SmartTube's own player. The AI model (Spleeter 2-stem, fp32 ONNX, run through sherpa-onnx) runs on the TV or phone itself. No server or computer is needed.

## Build

```bash
./scripts/fetch-voice-only.sh          # sherpa-onnx native libs + model, sha256-checked
./gradlew :smarttubetv:assembleStfdroidDebug
```

The APKs are written to `smarttubetv/build/outputs/apk/stfdroid/debug/`. Use `armeabi-v7a` for Chromecast with Google TV and most TV boxes, and `arm64-v8a` for phones. The app installs as **SmartTube Voice** (`app.smarttube.voice`) next to the normal SmartTube.

## Use

- Voice only is **on by default**. To switch it off or on, open the player's **HQ** button (Advanced playback settings) and use **Voice only (remove music)**. A **red** remote button also toggles it, if your remote has one.
- When you open a video, the first clean audio is ready after about 5–10 s. Until then the video is paused. After that the AI stays ahead of playback.

## How it works

- `common/.../voiceonly/VoiceOnlyController.kt` is a `PlayerEventListener`.
  - It mutes SmartTube's player and plays the vocal stem in a second ExoPlayer.
  - That second player is kept in sync with the video (resync when drift is over 120 ms) and matches the playback speed.
  - Volume changes are forwarded to the vocal player.
- `VoiceEngine.kt` splits the audio into chunks of about 11 s, each with 0.5 s of context, so that every window fits exactly one Spleeter block (512 STFT frames). sherpa-onnx pads inputs up to whole blocks, so a longer window would waste most of a block.
  - The chunk under the playhead is cleaned first, and the next one is decoded while the AI works.
  - Cleaned chunks are stored as WAV files in the cache, for the current and previous video only.
- Audio source: the adaptive audio URL. When YouTube serves the adaptive formats over SABR only, it falls back to the audio track of the progressive itag 18 stream.
- `common/src/main/cpp/hm_sep.c` is a small JNI bridge to the sherpa-onnx C API.

Limits: Spleeter keeps all vocals, including singing. Live streams are not supported.
