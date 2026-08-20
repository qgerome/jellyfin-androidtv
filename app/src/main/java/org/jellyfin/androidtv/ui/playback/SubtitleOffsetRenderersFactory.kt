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
