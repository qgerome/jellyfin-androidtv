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
