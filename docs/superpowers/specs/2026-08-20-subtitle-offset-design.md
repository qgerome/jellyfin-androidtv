# Subtitle Offset — Design

**Date:** 2026-08-20
**Target:** `jellyfin-androidtv`, legacy video player (the production default)
**Upstream context:** resurrects the subtitle-delay feature lost when LibVLC was removed (PR #1731, 2022); addresses the open enhancement issue jellyfin/jellyfin-androidtv#2479 (subtitle half only)
**Rollout:** personal sideloaded build first; code kept upstream-shaped for a later PR

## Problem

Subtitles are frequently out of sync with the video (bad sidecar timings, remuxed files, transcode drift). The app has no way to correct this during playback. jellyfin-web has had a client-side "Subtitle Offset" since PR jellyfin-web#220; Android TV users have nothing since the LibVLC backend was dropped. media3/ExoPlayer exposes no subtitle-offset API (androidx/media#1976 is open), so the offset must be implemented inside this app, client-side. The Jellyfin server API has no offset parameter either.

## Requirements

- Adjust subtitle timing during playback, both directions, applied instantly (no seek, no rebuffer).
- Range ±30 s, step 100 ms, default 0 (jellyfin-web parity).
- **Sign convention: positive offset shows subtitles sooner** (matches jellyfin-web's cue-shift semantics).
- Transient: reset to 0 when a new item starts and when the subtitle track changes.
- Works for every subtitle path that is rendered client-side:
  - external/sidecar text tracks (SRT, VTT, …) — delivered as `MediaItem.SubtitleConfiguration`
  - embedded text tracks (muxed, decoded by ExoPlayer)
  - HLS subtitle tracks
  - embedded bitmap subs (PGS) decoded by ExoPlayer's text pipeline
  - ASS/SSA rendered by libass (when `assDirectPlay` is enabled)
- Burned-in subtitles (ENCODE delivery / forced burn-during-transcode) cannot be offset client-side; the UI must say so instead of silently doing nothing.
- Subtitle offset only. Audio delay is out of scope (different mechanism; possible follow-up).
- Legacy player only. The playback-rewrite modules have no subtitle track model yet (`TODO`s in `playback/jellyfin/…/tracks.kt`); rewrite support is explicitly out of scope.

## Mechanism (approved: render-position shift)

media3 1.11.0's `ForwardingRenderer` (public, non-final, `@UnstableApi`) forwards
`render(positionUs, elapsedRealtimeUs)`. Both subtitle renderers pick what to display purely
from `positionUs`:

- `TextRenderer` (final class) resolves cues by comparing `positionUs` with cue timestamps
  (both the `CuesWithTiming` and legacy paths).
- libass's `AssRenderer` (a `NoSampleRenderer` from `io.github.peerless2012:ass-media`) does
  nothing but write `positionUs` into `AssHandler.videoTime`, which drives the libass clock.

Wrapping both renderer types in a `ForwardingRenderer` subclass that calls
`super.render(positionUs + offsetUs, elapsedRealtimeUs)` therefore shifts every
client-rendered subtitle path with one shared value, live, in both directions. This mirrors
the decorator pattern already used by `AssRenderersFactory` in this codebase.

## Components

### 1. `SubtitleOffsetHolder` — state

`app/src/main/java/org/jellyfin/androidtv/ui/playback/SubtitleOffsetRenderersFactory.kt`
(same file as the factory; the whole mechanism is one small file)

- `@Volatile var offsetMs: Long = 0`, setter clamps to ±30 000.
- Written from the UI thread, read on ExoPlayer's playback thread each render pass (~10 ms),
  so changes apply effectively instantly.

Constants: `STEP_MS = 100`, `MAX_OFFSET_MS = 30_000`.

### 2. `SubtitleOffsetRenderersFactory` — mechanism

Same file. Implements `RenderersFactory`, decorating a delegate:

- `createRenderers(...)`: call the delegate, then map the returned array — wrap each renderer
  that `is TextRenderer` or `is AssRenderer` in `SubtitleOffsetRenderer` (a
  `ForwardingRenderer` subclass overriding `render` to add `holder.offsetMs * 1000`).
- `createSecondaryRenderer(...)`: delegate unchanged (secondary renderers are for video
  pre-warming; not a subtitle concern).

Wiring in `VideoManager.configureExoplayerBuilder(...)`: wrap the final factory in **both**
branches — `SubtitleOffsetRenderersFactory(AssRenderersFactory(...), holder)` when libass is
on, `SubtitleOffsetRenderersFactory(defaultRendererFactory, holder)` otherwise. The holder is
a `VideoManager` field created before the builder call.

`VideoManager` API: `setSubtitleOffsetMs(long)` / `getSubtitleOffsetMs()`.
`PlaybackController` delegates to them (same shape as `setPlaybackSpeed`).

Behavior is byte-for-byte identical to today when offset == 0.

### 3. Reset points

- `PlaybackController.startItem(...)`: set offset to 0 before playback of a new item begins.
- `PlaybackControllerHelper.setSubtitleIndex(...)`: set offset to 0 whenever the selected
  subtitle track changes (including to "None" and the burn-in restart path).

### 4. `SubtitleOffsetAction` — UI

`app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/action/SubtitleOffsetAction.kt`

Follows the `PlaybackSpeedAction` / `ClosedCaptionsAction` conventions exactly:

- Subclass `CustomAction`; new vector drawable (timer/subtitle glyph).
- Registered in `CustomPlaybackTransportControlGlue.initActions()`; added to the secondary
  action row in `addMediaActions()` when `playerAdapter.hasSubs()`; dismissed in
  `onDetachedFromHost()`.
- `handleClickAction(...)`:
  - If subtitles are burned in (`PlaybackController` burn-in state — expose a
    `isBurningSubtitles()` accessor for the existing `burningSubs` field): show a toast
    explaining the offset can't apply to burned-in subtitles (and that ASS needs libass
    direct-play enabled to avoid burn-in).
  - If no subtitle track is selected (`subtitleStreamIndex` unset/-1): toast prompting to
    enable subtitles first.
  - Otherwise show the stepper popup.
- Stepper popup: a `PopupWindow` anchored to the action button, D-pad navigable
  (three focusable controls: `− 100 ms` | current value, click = reset to 0 | `+ 100 ms`),
  value rendered as signed seconds (e.g. `+0.5 s`). Calls
  `leanbackOverlayFragment.setFading(false)` while open, `setFading(true)` on dismiss.
  Buttons clamp at ±30 s. The popup stays open across presses (this is why a `PopupMenu`,
  which dismisses on every click, is not used).
- Strings: new English entries in `values/strings.xml`; the orphaned LibVLC-era
  `lbl_subtitle_delay` is removed or repurposed. Translations are Weblate's job at PR time.

## Data flow

Remote click → `SubtitleOffsetAction` popup → `PlaybackController.setSubtitleOffsetMs(x)`
→ `VideoManager.setSubtitleOffsetMs(x)` → `SubtitleOffsetHolder.offsetMs` (volatile write)
→ next `SubtitleOffsetRenderer.render(...)` pass reads it and shifts `positionUs`
→ `TextRenderer` cue resolution / `AssHandler.videoTime` move by the offset.

UI label reads back via `PlaybackController.getSubtitleOffsetMs()`.

## Edge cases

- **Burn-in (ENCODE / burn-during-transcode):** control shows explanatory toast; no popup.
- **Large positive offset at the buffer edge:** a cue whose (shifted) display time refers to
  data not yet extracted appears as soon as it is buffered. Degrades gracefully.
- **Seek while offset active:** `resetPosition` flushes with the unshifted position while
  `render` uses the shifted one. Expected worst case is a brief cue flash right after a
  seek. If device testing shows artifacts, the mitigation is shifting `resetPosition`'s
  argument in the wrapper as well.
- **Live TV:** offset permitted; no special-casing (unlike playback speed, an offset is
  harmless there).
- **Quality switch / transcode restart:** goes through `startItem` → reset covers it.
- **Player error/retry paths:** holder lives on `VideoManager`; every restart passes
  `startItem`, so state can never leak between items.

## Testing

- **Unit tests** (`app/src/test`): holder clamping, step arithmetic, reset-on-track-change
  and reset-on-new-item behavior (via the `PlaybackController` seams touched).
- **Device matrix** (sideloaded debug build, real content):
  1. External SRT — offset both directions, verify instant effect.
  2. Embedded text track (mkv).
  3. Embedded PGS (bitmap path).
  4. ASS with libass direct-play enabled.
  5. Transcode with burn-in — control shows toast, no popup.
  6. Seek forward/backward with a ±2 s offset active — no stuck/duplicated cues.
  7. Subtitle track switch — offset resets to 0.
  8. Next episode / new item — offset resets to 0.

## Out of scope

- Audio delay (issue #2479's other half) — follow-up, different mechanism.
- Playback-rewrite player support — blocked on its missing subtitle track model.
- Persisted offsets (global or per-item).
- Server-side anything — no API exists for it.

## Key references

- `app/src/main/java/org/jellyfin/androidtv/ui/playback/VideoManager.java` — player build,
  `configureExoplayerBuilder` (factory wiring point), subtitle styling.
- `app/src/main/java/org/jellyfin/androidtv/ui/playback/PlaybackController.java` —
  `burningSubs`, `startItem`, `setPlaybackSpeed` (delegation template).
- `app/src/main/java/org/jellyfin/androidtv/ui/playback/PlaybackControllerHelper.kt` —
  `setSubtitleIndex` (track change reset point).
- `app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/CustomPlaybackTransportControlGlue.java`
  — action registration/rows/dismissal.
- `app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/action/PlaybackSpeedAction.kt`
  — closest existing action template.
- media3 1.11.0 `ForwardingRenderer`, `TextRenderer` (final; position-driven cue output).
- libass extension: `io.github.peerless2012:ass-media` 0.5.1
  (github.com/peerless2012/libass-android) — `AssRenderersFactory` decorator pattern,
  `AssRenderer.render` → `AssHandler.videoTime`.
- Upstream: jellyfin-androidtv#2479 (open tracking issue), #1731 (removed LibVLC-era
  feature), jellyfin-web#220 (web implementation), androidx/media#1976 (no media3 API).
