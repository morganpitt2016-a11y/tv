---
name: tv-media-pipeline
description: Use when working on playback in MinimalTVLauncher - ExoPlayer/Media3, stutter, dropped frames, black screen, wrong refresh rate, HDR, 4K, HEVC, Dolby, no sound, soundbar, lip sync, buffering, live TV, subtitles, recordings - or when asked to upgrade Media3.
---

# How video and sound work here

Everything plays through Media3 ExoPlayer in `PlayerActivity.kt` (`newPlayer()`, then `start()`). The guide's small picture is
a second, simpler player in `LiveGuideActivity.kt`. Netflix, Prime and so on are separate apps: none of this touches them.

**Media3 is pinned to 1.3.1** because `org.jellyfin.media3:media3-ffmpeg-decoder` must match it exactly. Upgrade both or neither.

**Stream links contain the provider's login** (`Xtream.liveUrl`). Never print, log, commit or paste one. The provider allows
**one stream at a time**: opening another cuts off a recording or whatever is playing. Never test-stream while either runs.

## Picture

| Part | How it works |
|---|---|
| Decoding | The TV's hardware decoders (`c2.amlogic.*`: AVC, HEVC, VP9, MPEG-2). **No hardware AV1** on the Chromecast (`sabrina`) |
| Tunnelled playback | `tunnelNow()` hands frames straight to the video layer. Turned on for anything wider than 1920, HDR (PQ or HLG), 10-bit from 1600 wide, and any HEVC while the colour lights are on. `freshTitle()` turns it off again |
| HDR / SDR | The app does **no tone mapping**. HDR frames go out tunnelled and the box and TV handle them. `AvBadges.kt` only labels |
| Refresh rate | `matchFrameRate()` picks a mode of the same resolution the frame rate divides into (24 to 24 Hz, 25 to 50 Hz, 30 to 60 Hz) through `preferredDisplayModeId`. Files that don't state a rate are timed over 90 frames (`measureFrameRate()`, films only). Setting: `match_frame_rate` |
| Colour lights | Read the picture, which costs frames. A frame guard backs off; picture always wins over lights |
| Buffers | Films: start at 2.5 s, hold 30 to 60 s. Live: start at 0.9 s, hold 4 to 30 s |

## Sound (`audio_format` setting)

| Value | Path |
|---|---|
| `auto` | Dolby goes to the soundbar untouched; the app's sound settings can't affect it |
| `decode`, `stereo` | Decoded here (FFmpeg for Dolby/DTS), through `VirtualSurround.stereo()` |
| `virtual` | Decoded here, mixed to surround-encoded stereo by `VirtualSurround.mixer()` |

- The decoding sink is built **without a Context on purpose**: with one it detects the TV's abilities and quietly passes Dolby through.
- `audioFallback`: if no track can be played, the player restarts once in passthrough.
- `SoundbarWake.kt` plays inaudible sound on Watch, guide and player screens so the soundbar doesn't swallow the first seconds. Only in decoding modes. Every `hold` needs its `release` in `onStop`.
- Android's own sound effects don't attach to decoded Dolby here; the mixer does that job.

## When a stream fails

`onPlayerError` works through: the ready-made connection, the plain link, the other live format (`.ts` / `.m3u8`), then four
retries over about half a minute for a server 5xx. Add a new recovery there, not beside it.

## Is it healthy?

Read the app's own log first: `tv_diag`, kind `player` (see **tv-os-build-deploy**). It records the audio tracks and decoder,
frame-rate switches, `dropped N frames`, tunnelling and errors with the HTTP code. Then, over adb:

```bash
adb shell dumpsys media_session | grep -c "state=PLAYING"                       # other apps only: our player has no media session
adb exec-out screencap -p > now.png                                             # ours: press Down first, then see if the clock moves
adb shell dumpsys display | grep -oE "mActiveModeId=[0-9]+" | head -1          # did the refresh rate switch?
adb shell dumpsys audio | grep "state:started"                                  # sound leaving the box (one is SoundbarWake, even when idle)
adb shell dumpsys media.metrics | grep -oE "codec=c2[a-z0-9._]+" | sort | uniq -c   # which decoders? (raw = plain sound)
adb logcat -d -t 2000 | grep -iE "AudioTrack|underrun|MediaCodec.*error" | sed -E 's#https?://[^ ]*#URL#g' | tail -20
```

`ffprobe -hide_banner <file>` on the Mac settles what a local file or recording really contains. Don't point it at a provider link.

| Symptom | Look at |
|---|---|
| Video black in a **screenshot** | Normal: the video layer isn't captured. Press Down twice, 5 s apart: the time on the player's line should move |
| Judder on slow pans | `frame rate` lines: no switch, or "no matching TV mode" |
| Drops every few seconds | `dropped` lines with `lights=true`: the lights are reading the picture |
| First seconds silent | `first sound after` and SoundbarWake; is `audio_format` `auto`? |
| Sound settings do nothing | "Dolby goes straight to the soundbar": it's `auto` |
| Stop-start playing | Buffer and network, `ERROR_CODE_IO_*`, not the decoder |

Change one thing, play the same scene, and compare the same numbers. Test at least: 1080p H.264, 720p 10-bit HEVC, 4K HDR, live `.ts`, and a Dolby Digital Plus file.
