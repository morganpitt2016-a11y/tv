---
name: tv-10ft-ui-guidelines
description: Use when adding or changing any screen, row, tile, button, pop-up, text size, animation or remote-control navigation in MinimalTVLauncher, or when something on the TV looks cut off, too big, hard to read, cheap, or the highlight gets lost or stuck.
---

# How this app looks and moves

The target is Apple TV (tvOS 26): real artwork, dark glass, one white highlight, calm springs. Plain Android Views built in
Kotlin: no Compose, no Leanback widgets, almost no XML. Extend the shared pieces below instead of making new ones.

## Sizes

The canvas is **960 x 540 dp** (screenshots are 1920 x 1080, so 2 px = 1 dp). The owner wants everything about a quarter
smaller than Apple's own sizes.

| Thing | Value |
|---|---|
| Side margin, Watch pages | `SIDE` = 40.5 dp (`WatchTiles.kt`). Text and buttons stay inside it; only artwork and scrolling rows run to the edge |
| Film tile | `TileArt.W` x `H` = 160 x 90 dp, corner `ROUND` 10, grows `GROW` 1.08 when highlighted |
| Row height | `TILE_ROW` 146, `RANK_ROW` 172 |
| Page title / big heading | 26 to 34 dp, `inter_semibold` |
| Section heading, buttons | 14 to 17 dp, `inter_semibold` |
| Body, tile names | 12 to 14 dp, `inter_medium` / `inter_regular` |
| Smallest text | 10.5 dp, only for badges and tile captions. Anything a person must read is 12 dp or more |

## Colours

`GlassUi.WHITE` for text, `SECONDARY` (60 % white) for detail, `INK` on a white highlight, `RED` for destructive or live only.
No accent colour, no flat colour blocks, no hard split between picture and panel (fade it), no gradients in brand colours.
Search is plain black. App and channel tiles use the real logo.

## Build with these

- Text: `GlassUi.text(c, words, sizeDp, font, colour)`. It carries the Bold Text and Larger Text settings; a bare `TextView` loses them.
- Surfaces: `GlassUi.panel` (over a picture), `GlassUi.sheet` (pop-ups), `GlassUi.installBackdrop` (behind a screen). They follow Reduce Transparency.
- Pop-ups and questions: `GlassDialog(this).title().message().button().show()`. Toasts: `GlassUi.toast`. Never Android's own.
- Motion: `Motion.spring` / `Motion.float` and its timings (`FOCUS` 180, `FADE` 220, `PANEL` 300, `HERO` 650 ms). Never hold up a key press for an animation.
- Pictures: `ImageLoader` and `TileArt`. Decode at the size shown; tiles are painted once off the main thread. A sharp official picture, or a clean fallback: never an upscaled one.

## The highlight

One item is always highlighted, and it is obvious from the sofa: white fill with `INK` text for buttons and rows, growth plus shadow for artwork. Colour alone is not enough.

- Focusable things need `isFocusable`, `isClickable` and a `contentDescription` (also what tests read).
- Rows stop at both ends: use `EdgeStopRecyclerView`, or point `nextFocusLeftId` / `nextFocusRightId` at the item itself.
- Something hidden must not take the highlight: `FOCUS_BLOCK_DESCENDANTS` on it (see `PlayerControls`).
- When content is replaced while highlighted, put the highlight back on the same item, or the first one.
- Growing items need room: `clipChildren = false` and `clipToPadding = false` on their row (`Motion.spring` does two levels). Flat tops or bottoms on a round button mean this was missed.
- Keep `FocusRing` (an accessibility setting) working: a card whose picture is only part of it sets the `R.id.focus_ring_target` tag.

## The remote

| Key | Always |
|---|---|
| Back | Closes the top-most thing first (pop-up, then panel, then page), and never leaves the app from inside one |
| Home | Goes home from anywhere (`HomeRedirectService.kt`) |
| OK / hold OK | Open / the small menu for that item |
| Black voice button | `VoiceActivity.isVoiceKey` first in every `dispatchKeyEvent` |
| Menu | Never the only way to do something: this remote hasn't got one |

Sideways must never silently change a setting on the way past; where Left/Right adjusts a tile, show the arrows on it.
No route may need more presses than it did before the change.

## Words

Plain British English, sentence case for sentences, Title Case for buttons and settings names, curly apostrophes. Errors say
what to do next ("Press OK to try again."). One name for one thing. Before adding a tile or setting, search for one that
already does it: the owner has had duplicates removed.

## Check it on the TV before saying it's done

With `tv.sh` from **tv-os-build-deploy**:

1. `walk` in all four directions from the first item, and back. `NOTHING HIGHLIGHTED` is a bug. `SAME` is right only at an edge.
2. Back from every new layer returns to the item you came from.
3. `shot`, then look at the picture at full size: clipped edges, text over busy art, uneven margins, missing art, long titles.
4. Repeat the longest title, an empty list and no internet.
5. Smoothness: `adb shell dumpsys gfxinfo com.morgan.minimallauncher reset`, scroll, then read `Janky frames` and the 90th percentile. Compare with the same scroll before the change.
