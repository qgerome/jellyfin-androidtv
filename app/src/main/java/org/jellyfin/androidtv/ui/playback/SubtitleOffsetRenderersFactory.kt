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
