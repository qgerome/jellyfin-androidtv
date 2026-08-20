# Subtitle Offset Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a live, in-playback subtitle timing offset (±30 s, 100 ms steps) to the legacy video player of jellyfin-androidtv.

**Architecture:** A `RenderersFactory` decorator wraps ExoPlayer's `TextRenderer` and libass's `AssRenderer` in `ForwardingRenderer` subclasses that shift the `positionUs` passed to `render()` by a shared volatile offset. Positive offset = subtitles appear sooner. The offset is transient: reset to 0 on every new item and on subtitle track change. A new leanback OSD action opens a D-pad stepper popup.

**Tech Stack:** Kotlin + Java (Android TV app), androidx.media3 1.11.0 (`ForwardingRenderer`, `@UnstableApi`), libass extension `io.github.peerless2012:ass-media` 0.5.1, androidx.leanback OSD, kotest (FunSpec) + mockk for unit tests, Gradle.

**Spec:** `docs/superpowers/specs/2026-08-20-subtitle-offset-design.md`

## Global Constraints

- Range clamp: **±30 000 ms**; step: **100 ms**; default **0**. Sign: **positive = subtitles shown sooner** (jellyfin-web parity).
- Zero behavior change when offset == 0.
- Legacy player only (`app/` module). Do not touch the `playback/` gradle modules.
- Kotlin/Java files in this repo are indented with **tabs** (see `.editorconfig`). Match surrounding style.
- media3 classes used here are `@UnstableApi` — Kotlin files need `@OptIn(UnstableApi::class)` on classes/functions using them (repo convention, see `PlaybackControllerHelper.kt`).
- Unit tests: kotest `FunSpec` + mockk, files under `app/src/test/kotlin/<path>` with package `org.jellyfin.androidtv.<path>` (note: test sources omit the `org/jellyfin/androidtv` directory prefix).
- Build: `./gradlew :app:assembleDebug`. Unit tests: `./gradlew :app:testDebugUnitTest`.
- Commit after every task; message style `<type>: <description>` (repo uses plain lowercase types: `feat:`, `fix:`, `docs:`).
- The orphaned string `lbl_subtitle_delay` (strings.xml:256, LibVLC leftover) is left untouched in this plan — removing it means touching every Weblate translation file; defer to the upstream-PR phase.

---

### Task 1: `SubtitleOffsetHolder` (state)

**Files:**
- Create: `app/src/main/java/org/jellyfin/androidtv/ui/playback/SubtitleOffsetRenderersFactory.kt`
- Test: `app/src/test/kotlin/ui/playback/SubtitleOffsetTests.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: `class SubtitleOffsetHolder` with `@Volatile var offsetMs: Long` (clamped setter), companion constants `STEP_MS: Long = 100`, `MAX_OFFSET_MS: Long = 30_000`. Java callers see `getOffsetMs()`/`setOffsetMs(long)`.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/kotlin/ui/playback/SubtitleOffsetTests.kt`:

```kotlin
package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SubtitleOffsetTests : FunSpec({
	test("SubtitleOffsetHolder defaults to zero offset") {
		SubtitleOffsetHolder().offsetMs shouldBe 0L
	}

	test("SubtitleOffsetHolder stores values within range") {
		val holder = SubtitleOffsetHolder()
		holder.offsetMs = 500L
		holder.offsetMs shouldBe 500L
		holder.offsetMs = -2_500L
		holder.offsetMs shouldBe -2_500L
	}

	test("SubtitleOffsetHolder clamps values outside the maximum range") {
		val holder = SubtitleOffsetHolder()
		holder.offsetMs = 31_000L
		holder.offsetMs shouldBe SubtitleOffsetHolder.MAX_OFFSET_MS
		holder.offsetMs = -31_000L
		holder.offsetMs shouldBe -SubtitleOffsetHolder.MAX_OFFSET_MS
	}

	test("SubtitleOffsetHolder step is 100ms and max is 30 seconds") {
		SubtitleOffsetHolder.STEP_MS shouldBe 100L
		SubtitleOffsetHolder.MAX_OFFSET_MS shouldBe 30_000L
	}
})
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "org.jellyfin.androidtv.ui.playback.SubtitleOffsetTests"`
Expected: FAILURE — compilation error, `unresolved reference: SubtitleOffsetHolder`.

- [ ] **Step 3: Write minimal implementation**

Create `app/src/main/java/org/jellyfin/androidtv/ui/playback/SubtitleOffsetRenderersFactory.kt`:

```kotlin
package org.jellyfin.androidtv.ui.playback

/**
 * Holds the user-requested subtitle timing offset for the current playback.
 * Written from the UI thread, read on ExoPlayer's playback thread every render pass.
 * Positive values make subtitles appear sooner.
 */
class SubtitleOffsetHolder {
	@Volatile
	var offsetMs: Long = 0L
		set(value) {
			field = value.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
		}

	companion object {
		const val STEP_MS = 100L
		const val MAX_OFFSET_MS = 30_000L
	}
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "org.jellyfin.androidtv.ui.playback.SubtitleOffsetTests"`
Expected: BUILD SUCCESSFUL, all 4 tests pass.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/org/jellyfin/androidtv/ui/playback/SubtitleOffsetRenderersFactory.kt app/src/test/kotlin/ui/playback/SubtitleOffsetTests.kt
git commit -m "feat: add subtitle offset holder"
```

---

### Task 2: `SubtitleOffsetRenderer` + `SubtitleOffsetRenderersFactory` (mechanism)

**Files:**
- Modify: `app/src/main/java/org/jellyfin/androidtv/ui/playback/SubtitleOffsetRenderersFactory.kt` (append to the Task 1 file)
- Test: `app/src/test/kotlin/ui/playback/SubtitleOffsetTests.kt` (append)

**Interfaces:**
- Consumes: `SubtitleOffsetHolder` (Task 1); media3 `ForwardingRenderer`, `TextRenderer`, `RenderersFactory`; libass `io.github.peerless2012.ass.media.render.AssRenderer`.
- Produces: `class SubtitleOffsetRenderersFactory(delegate: RenderersFactory, holder: SubtitleOffsetHolder) : RenderersFactory` — Java-constructible via `new SubtitleOffsetRenderersFactory(delegate, holder)`. `internal class SubtitleOffsetRenderer(renderer: Renderer, holder: SubtitleOffsetHolder)` (internal, test-visible only).

- [ ] **Step 1: Write the failing tests**

Append to `app/src/test/kotlin/ui/playback/SubtitleOffsetTests.kt` — add imports at top:

```kotlin
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.text.TextRenderer
import io.github.peerless2012.ass.media.render.AssRenderer
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
```

and add these tests inside the `FunSpec({ ... })` body:

```kotlin
	test("SubtitleOffsetRenderer shifts render position by the offset") {
		val delegate = mockk<Renderer>(relaxed = true)
		val holder = SubtitleOffsetHolder()
		val renderer = SubtitleOffsetRenderer(delegate, holder)

		holder.offsetMs = 500L
		renderer.render(1_000_000L, 42L)

		verify { delegate.render(1_500_000L, 42L) }
	}

	test("SubtitleOffsetRenderer passes position through unchanged at zero offset") {
		val delegate = mockk<Renderer>(relaxed = true)
		val renderer = SubtitleOffsetRenderer(delegate, SubtitleOffsetHolder())

		renderer.render(1_000_000L, 42L)

		verify { delegate.render(1_000_000L, 42L) }
	}

	test("SubtitleOffsetRenderer shifts position backwards for negative offsets") {
		val delegate = mockk<Renderer>(relaxed = true)
		val holder = SubtitleOffsetHolder()
		val renderer = SubtitleOffsetRenderer(delegate, holder)

		holder.offsetMs = -200L
		renderer.render(1_000_000L, 42L)

		verify { delegate.render(800_000L, 42L) }
	}

	test("SubtitleOffsetRenderersFactory wraps text and ass renderers only") {
		val textRenderer = mockk<TextRenderer>(relaxed = true)
		val assRenderer = mockk<AssRenderer>(relaxed = true)
		val videoRenderer = mockk<Renderer>(relaxed = true)
		val delegate = mockk<RenderersFactory> {
			every { createRenderers(any(), any(), any(), any(), any()) } returns
				arrayOf(videoRenderer, textRenderer, assRenderer)
		}

		val renderers = SubtitleOffsetRenderersFactory(delegate, SubtitleOffsetHolder())
			.createRenderers(mockk(), mockk(), mockk(), mockk(), mockk())

		renderers.size shouldBe 3
		renderers[0] shouldBeSameInstanceAs videoRenderer
		renderers[1].shouldBeInstanceOf<SubtitleOffsetRenderer>()
		renderers[2].shouldBeInstanceOf<SubtitleOffsetRenderer>()
	}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "org.jellyfin.androidtv.ui.playback.SubtitleOffsetTests"`
Expected: FAILURE — compilation error, `unresolved reference: SubtitleOffsetRenderer`.

- [ ] **Step 3: Write the implementation**

Append to `app/src/main/java/org/jellyfin/androidtv/ui/playback/SubtitleOffsetRenderersFactory.kt`. Replace the file's imports with:

```kotlin
package org.jellyfin.androidtv.ui.playback

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.peerless2012.ass.media.render.AssRenderer
```

and append below `SubtitleOffsetHolder`:

```kotlin
/**
 * Wraps a subtitle renderer so the position it renders at is shifted by the user's
 * subtitle offset. Shifting the position forward makes the renderer select cues
 * earlier, i.e. subtitles appear sooner. Works for ExoPlayer's [TextRenderer]
 * (embedded, external and HLS text tracks plus bitmap subs like PGS) and for
 * libass' [AssRenderer], which derives the libass clock from the render position.
 */
@OptIn(UnstableApi::class)
internal class SubtitleOffsetRenderer(
	renderer: Renderer,
	private val holder: SubtitleOffsetHolder,
) : ForwardingRenderer(renderer) {
	override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
		super.render(positionUs + holder.offsetMs * 1000L, elapsedRealtimeUs)
	}
}

/**
 * [RenderersFactory] decorator that wraps all subtitle renderers created by [delegate]
 * in a [SubtitleOffsetRenderer] sharing a single [SubtitleOffsetHolder].
 * No-op while the offset is 0.
 */
@OptIn(UnstableApi::class)
class SubtitleOffsetRenderersFactory(
	private val delegate: RenderersFactory,
	private val holder: SubtitleOffsetHolder,
) : RenderersFactory {
	override fun createRenderers(
		eventHandler: Handler,
		videoRendererEventListener: VideoRendererEventListener,
		audioRendererEventListener: AudioRendererEventListener,
		textRendererOutput: TextOutput,
		metadataRendererOutput: MetadataOutput,
	): Array<Renderer> = delegate.createRenderers(
		eventHandler,
		videoRendererEventListener,
		audioRendererEventListener,
		textRendererOutput,
		metadataRendererOutput,
	).map { renderer ->
		when (renderer) {
			is TextRenderer, is AssRenderer -> SubtitleOffsetRenderer(renderer, holder)
			else -> renderer
		}
	}.toTypedArray()

	override fun createSecondaryRenderer(
		renderer: Renderer,
		eventHandler: Handler,
		videoRendererEventListener: VideoRendererEventListener,
		audioRendererEventListener: AudioRendererEventListener,
		textRendererOutput: TextOutput,
		metadataRendererOutput: MetadataOutput,
	): Renderer? = delegate.createSecondaryRenderer(
		renderer,
		eventHandler,
		videoRendererEventListener,
		audioRendererEventListener,
		textRendererOutput,
		metadataRendererOutput,
	)
}
```

Note: `createRenderers` mock args in the test use `mockk()` for `Handler` etc. — no Android framework needed because nothing is invoked on them.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "org.jellyfin.androidtv.ui.playback.SubtitleOffsetTests"`
Expected: BUILD SUCCESSFUL, all 8 tests pass.
If `mockk<TextRenderer>` fails with "final class" errors, mockk's inline agent is not active; fix by using `mockk<TextRenderer>(relaxed = true)` — the repo's mockk version supports final classes on JVM by default.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/org/jellyfin/androidtv/ui/playback/SubtitleOffsetRenderersFactory.kt app/src/test/kotlin/ui/playback/SubtitleOffsetTests.kt
git commit -m "feat: add position-shifting subtitle offset renderers factory"
```

---

### Task 3: Wire the factory into `VideoManager`

**Files:**
- Modify: `app/src/main/java/org/jellyfin/androidtv/ui/playback/VideoManager.java` (field near line 94; factory wiring at lines 240–250; new methods next to `setPlaybackSpeed` around line 593)

**Interfaces:**
- Consumes: `SubtitleOffsetHolder`, `SubtitleOffsetRenderersFactory` (Tasks 1–2).
- Produces: `public void setSubtitleOffsetMs(long offsetMs)` and `public long getSubtitleOffsetMs()` on `VideoManager`.

- [ ] **Step 1: Add the holder field**

In `VideoManager.java`, below the existing field `private final HttpDataSource.Factory exoPlayerHttpDataSourceFactory = ...` (line 94), add:

```java
    private final SubtitleOffsetHolder subtitleOffsetHolder = new SubtitleOffsetHolder();
```

(No import needed — same package.)

- [ ] **Step 2: Wrap the renderers factories**

In `configureExoplayerBuilder(...)`, the current code is:

```java
        if (assHandler != null) {
            AssSubtitleParserFactory assSubtitleParserFactory = new AssSubtitleParserFactory(assHandler);
            ExtractorsFactory assExtractorsFactory = AssPlayerKt.withAssMkvSupport(extractorsFactory, assSubtitleParserFactory, assHandler);
            DefaultMediaSourceFactory mediaSourceFactory = new DefaultMediaSourceFactory(dataSourceFactory, assExtractorsFactory);
            mediaSourceFactory.setSubtitleParserFactory(assSubtitleParserFactory);
            exoPlayerBuilder.setMediaSourceFactory(mediaSourceFactory);
            exoPlayerBuilder.setRenderersFactory(new AssRenderersFactory(assHandler, defaultRendererFactory));
        } else {
            exoPlayerBuilder.setRenderersFactory(defaultRendererFactory);
            exoPlayerBuilder.setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory));
        }
```

Change only the two `setRenderersFactory` calls:

```java
            exoPlayerBuilder.setRenderersFactory(new SubtitleOffsetRenderersFactory(new AssRenderersFactory(assHandler, defaultRendererFactory), subtitleOffsetHolder));
```

and

```java
            exoPlayerBuilder.setRenderersFactory(new SubtitleOffsetRenderersFactory(defaultRendererFactory, subtitleOffsetHolder));
```

- [ ] **Step 3: Add accessor methods**

Below `setPlaybackSpeed(float speed)` (ends around line 601), add:

```java
    public long getSubtitleOffsetMs() {
        return subtitleOffsetHolder.getOffsetMs();
    }

    public void setSubtitleOffsetMs(long offsetMs) {
        Timber.d("Setting subtitle offset: %d ms", offsetMs);
        subtitleOffsetHolder.setOffsetMs(offsetMs);
    }
```

- [ ] **Step 4: Verify it compiles**

Run: `./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/org/jellyfin/androidtv/ui/playback/VideoManager.java
git commit -m "feat: wire subtitle offset renderers factory into video manager"
```

---

### Task 4: `PlaybackController` seams + reset points

**Files:**
- Modify: `app/src/main/java/org/jellyfin/androidtv/ui/playback/PlaybackController.java` (accessors near `setPlaybackSpeed` line 180; reset in `startItem` near line 679)
- Modify: `app/src/main/java/org/jellyfin/androidtv/ui/playback/PlaybackControllerHelper.kt` (reset in `setSubtitleIndex`, line 56)

**Interfaces:**
- Consumes: `VideoManager.setSubtitleOffsetMs`/`getSubtitleOffsetMs` (Task 3); existing `protected boolean burningSubs` field, `hasInitializedVideoManager()`.
- Produces: on `PlaybackController`: `public void setSubtitleOffsetMs(long)`, `public long getSubtitleOffsetMs()`, `public boolean isBurningSubs()`. (Kotlin callers see `subtitleOffsetMs` and `isBurningSubs` properties.)

- [ ] **Step 1: Add delegation + burn-in accessor**

In `PlaybackController.java`, directly below `setPlaybackSpeed(float speed)` (line 185), add:

```java
    public long getSubtitleOffsetMs() {
        if (hasInitializedVideoManager()) {
            return mVideoManager.getSubtitleOffsetMs();
        }
        return 0;
    }

    public void setSubtitleOffsetMs(long offsetMs) {
        if (hasInitializedVideoManager()) {
            mVideoManager.setSubtitleOffsetMs(offsetMs);
        }
    }

    public boolean isBurningSubs() {
        return burningSubs;
    }
```

- [ ] **Step 2: Reset on new item**

In `startItem(...)`, the existing block at lines 678–680 is:

```java
        // set playback speed to user selection, or 1 if we're watching live-tv
        if (mVideoManager != null)
            mVideoManager.setPlaybackSpeed(isLiveTv() ? 1.0f : mRequestedPlaybackSpeed);
```

Change it to:

```java
        // set playback speed to user selection, or 1 if we're watching live-tv
        if (mVideoManager != null) {
            mVideoManager.setPlaybackSpeed(isLiveTv() ? 1.0f : mRequestedPlaybackSpeed);
            // the subtitle offset is transient and only applies to a single item
            mVideoManager.setSubtitleOffsetMs(0);
        }
```

- [ ] **Step 3: Reset on subtitle track change**

In `PlaybackControllerHelper.kt`, `setSubtitleIndex` currently starts:

```kotlin
	Timber.i("Switching subtitles from index ${mCurrentOptions.subtitleStreamIndex} to $index")

	// Already using this subtitle index
	if (mCurrentOptions.subtitleStreamIndex == index && !force) return
```

Insert the reset immediately after the early return (so a no-op call keeps the offset):

```kotlin
	// Already using this subtitle index
	if (mCurrentOptions.subtitleStreamIndex == index && !force) return

	// The subtitle offset is specific to a single subtitle track
	setSubtitleOffsetMs(0)
```

(The recursive `setSubtitleIndex(-1)` fallback calls re-run this reset; that is harmless — it is already 0.)

- [ ] **Step 4: Verify it compiles and tests still pass**

Run: `./gradlew :app:assembleDebug :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL, all unit tests pass.

Note (deviation from the spec's testing section): the reset behaviors are NOT unit-tested. `PlaybackController`'s constructor resolves Koin injections and `setSubtitleIndex` drives a real ExoPlayer track selector, so unit-testing these seams would mean bootstrapping Koin plus deep ExoPlayer mocks for two one-line resets. The device matrix in Task 6 covers both resets explicitly instead.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/org/jellyfin/androidtv/ui/playback/PlaybackController.java app/src/main/java/org/jellyfin/androidtv/ui/playback/PlaybackControllerHelper.kt
git commit -m "feat: expose subtitle offset on playback controller with transient resets"
```

---

### Task 5: OSD action + stepper popup

**Files:**
- Modify: `app/src/main/res/values/strings.xml` (add 4 strings near `lbl_subtitle_track`, line 208)
- Create: `app/src/main/res/layout/subtitle_offset_popup.xml`
- Create: `app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/action/SubtitleOffsetAction.kt`
- Modify: `app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/CustomPlaybackTransportControlGlue.java` (field ~line 64, `initActions` ~line 205, `addMediaActions` ~line 285, `onDetachedFromHost` ~line 116)

**Interfaces:**
- Consumes: `PlaybackController.subtitleOffsetMs` / `isBurningSubs` / `getSubtitleStreamIndex()` (Task 4), `SubtitleOffsetHolder.STEP_MS` (Task 1), `CustomAction` base class, `Utils.showToast(Context, Int)`, view binding `SubtitleOffsetPopupBinding` (generated from the layout).
- Produces: `SubtitleOffsetAction` with `handleClickAction(...)` and `fun dismissPopup()`; registered as `subtitleOffsetAction` in the glue.

- [ ] **Step 1: Add strings**

In `app/src/main/res/values/strings.xml`, below `<string name="lbl_subtitle_track">Select subtitle track</string>` (line 208), add:

```xml
    <string name="lbl_subtitle_offset">Subtitle offset</string>
    <string name="subtitle_offset_hint">Positive values show subtitles sooner</string>
    <string name="subtitle_offset_burned_in">Subtitle offset is not available for burned-in subtitles</string>
    <string name="subtitle_offset_no_track">Select a subtitle track to adjust its offset</string>
```

- [ ] **Step 2: Create the popup layout**

Create `app/src/main/res/layout/subtitle_offset_popup.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools"
    android:layout_width="wrap_content"
    android:layout_height="wrap_content"
    android:orientation="vertical"
    android:background="#E6101010"
    android:padding="16dp">

    <LinearLayout
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:orientation="horizontal"
        android:gravity="center_vertical">

        <Button
            android:id="@+id/subtitle_offset_decrease"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            tools:text="-0.1 s" />

        <Button
            android:id="@+id/subtitle_offset_value"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:minWidth="96dp"
            tools:text="+0.0 s" />

        <Button
            android:id="@+id/subtitle_offset_increase"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            tools:text="+0.1 s" />
    </LinearLayout>

    <TextView
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="center_horizontal"
        android:layout_marginTop="8dp"
        android:text="@string/subtitle_offset_hint"
        android:textSize="12sp" />
</LinearLayout>
```

- [ ] **Step 3: Create the action**

Create `app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/action/SubtitleOffsetAction.kt`:

```kotlin
package org.jellyfin.androidtv.ui.playback.overlay.action

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.databinding.SubtitleOffsetPopupBinding
import org.jellyfin.androidtv.ui.playback.PlaybackController
import org.jellyfin.androidtv.ui.playback.SubtitleOffsetHolder
import org.jellyfin.androidtv.ui.playback.overlay.CustomPlaybackTransportControlGlue
import org.jellyfin.androidtv.ui.playback.overlay.VideoPlayerAdapter
import org.jellyfin.androidtv.util.Utils
import java.util.Locale

class SubtitleOffsetAction(
	context: Context,
	customPlaybackTransportControlGlue: CustomPlaybackTransportControlGlue,
) : CustomAction(context, customPlaybackTransportControlGlue) {
	private var popup: PopupWindow? = null

	init {
		initializeWithIcon(R.drawable.ic_tv_timer)
	}

	override fun handleClickAction(
		playbackController: PlaybackController,
		videoPlayerAdapter: VideoPlayerAdapter,
		context: Context,
		view: View,
	) {
		if (playbackController.isBurningSubs) {
			Utils.showToast(context, R.string.subtitle_offset_burned_in)
			return
		}
		if (playbackController.subtitleStreamIndex == -1) {
			Utils.showToast(context, R.string.subtitle_offset_no_track)
			return
		}

		videoPlayerAdapter.leanbackOverlayFragment.setFading(false)
		dismissPopup()

		val binding = SubtitleOffsetPopupBinding.inflate(LayoutInflater.from(context))
		val stepSeconds = SubtitleOffsetHolder.STEP_MS / 1000f
		binding.subtitleOffsetDecrease.text = String.format(Locale.US, "-%.1f s", stepSeconds)
		binding.subtitleOffsetIncrease.text = String.format(Locale.US, "+%.1f s", stepSeconds)

		fun updateValueLabel() {
			binding.subtitleOffsetValue.text =
				String.format(Locale.US, "%+.1f s", playbackController.subtitleOffsetMs / 1000f)
		}

		binding.subtitleOffsetDecrease.setOnClickListener {
			playbackController.subtitleOffsetMs -= SubtitleOffsetHolder.STEP_MS
			updateValueLabel()
		}
		binding.subtitleOffsetIncrease.setOnClickListener {
			playbackController.subtitleOffsetMs += SubtitleOffsetHolder.STEP_MS
			updateValueLabel()
		}
		binding.subtitleOffsetValue.setOnClickListener {
			playbackController.subtitleOffsetMs = 0
			updateValueLabel()
		}
		updateValueLabel()

		popup = PopupWindow(
			binding.root,
			ViewGroup.LayoutParams.WRAP_CONTENT,
			ViewGroup.LayoutParams.WRAP_CONTENT,
			true,
		).apply {
			isOutsideTouchable = true
			setOnDismissListener {
				videoPlayerAdapter.leanbackOverlayFragment.setFading(true)
				popup = null
			}
			showAsDropDown(view)
		}
		binding.subtitleOffsetIncrease.requestFocus()
	}

	fun dismissPopup() {
		popup?.dismiss()
	}
}
```

Note: `playbackController.subtitleOffsetMs -= STEP_MS` compiles because Task 4 added both the getter and setter; clamping happens inside `SubtitleOffsetHolder`.

- [ ] **Step 4: Register the action in the glue**

In `CustomPlaybackTransportControlGlue.java`:

1. Import (with the other action imports, around line 40):
```java
import org.jellyfin.androidtv.ui.playback.overlay.action.SubtitleOffsetAction;
```
2. Field (below `private ZoomAction zoomAction;`, line 64):
```java
    private SubtitleOffsetAction subtitleOffsetAction;
```
3. In `initActions(Context context)` (after the `zoomAction` lines, ~line 204):
```java
        subtitleOffsetAction = new SubtitleOffsetAction(context, this);
        subtitleOffsetAction.setLabels(new String[]{context.getString(R.string.lbl_subtitle_offset)});
```
4. In `addMediaActions()`, before `secondaryActionsAdapter.add(zoomAction);` (line 285):
```java
        if (playerAdapter.hasSubs()) {
            secondaryActionsAdapter.add(subtitleOffsetAction);
        }
```
5. In `onDetachedFromHost()` (with the other dismiss calls, ~line 116):
```java
        subtitleOffsetAction.dismissPopup();
```

- [ ] **Step 5: Verify it compiles**

Run: `./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL. (View binding generates `SubtitleOffsetPopupBinding` from the layout automatically.)

- [ ] **Step 6: Commit**

```bash
git add app/src/main/res/values/strings.xml app/src/main/res/layout/subtitle_offset_popup.xml app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/action/SubtitleOffsetAction.kt app/src/main/java/org/jellyfin/androidtv/ui/playback/overlay/CustomPlaybackTransportControlGlue.java
git commit -m "feat: add subtitle offset OSD action with stepper popup"
```

---

### Task 6: Full verification + device test pass

**Files:**
- No new files. Runs builds, lint, and the on-device matrix from the spec.

**Interfaces:**
- Consumes: everything from Tasks 1–5.
- Produces: a verified, sideloadable debug APK.

- [ ] **Step 1: Full local verification**

Run: `./gradlew :app:assembleDebug :app:testDebugUnitTest detekt`
Expected: BUILD SUCCESSFUL, all tests pass, no new detekt findings. (If the `detekt` task name differs, list tasks with `./gradlew tasks | grep -i detekt`.)

- [ ] **Step 2: Install on the TV / emulator**

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

(For a TV on the network: `adb connect <tv-ip>:5555` first. An Android TV emulator with the Jellyfin server reachable also works.)

- [ ] **Step 3: Device test matrix** (from the spec — check each)

- [ ] External SRT: offset ±2 s in both directions applies instantly, no rebuffer.
- [ ] Embedded text track (mkv): same.
- [ ] Embedded PGS (bitmap): same.
- [ ] ASS with libass direct-play enabled (Settings → Playback → enable ASS direct play): same.
- [ ] Transcode with burned-in subs: action shows the "not available" toast, no popup.
- [ ] No subtitle track selected: action shows the "select a track" toast.
- [ ] Seek forward/backward with ±2 s offset active: no stuck or duplicated cues (a brief cue flash right after seek is acceptable; if worse, apply the spec's mitigation: also shift `resetPosition`'s argument in `SubtitleOffsetRenderer`).
- [ ] Switch subtitle track: value resets to +0.0 s.
- [ ] Next episode: value resets to +0.0 s.
- [ ] Popup: D-pad left/right moves between the three buttons, OK activates, BACK closes, value button resets to 0, clamps at ±30.0 s.

- [ ] **Step 4: Final commit (fixes from device testing, if any)**

```bash
git add -A
git commit -m "fix: subtitle offset device-test fixes"
```

(Skip if no fixes were needed.)

---

## Deferred to the upstream-PR phase (documented, not planned here)

- Remove the orphaned `lbl_subtitle_delay` string (touches Weblate translation files).
- A dedicated icon asset (`ic_tv_timer` is reused for now).
- Reference issue jellyfin/jellyfin-androidtv#2479 in the PR; note that the playback-rewrite player and audio delay are out of scope.
