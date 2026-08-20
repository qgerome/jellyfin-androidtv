package org.jellyfin.androidtv.ui.playback

import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.text.TextRenderer
import io.github.peerless2012.ass.media.render.AssRenderer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify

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

	test("SubtitleOffsetRenderer reports ended on a final stream when the offset is negative") {
		val delegate = mockk<Renderer>(relaxed = true)
		every { delegate.isEnded() } returns false
		every { delegate.isCurrentStreamFinal() } returns true
		val holder = SubtitleOffsetHolder()
		val renderer = SubtitleOffsetRenderer(delegate, holder)

		holder.offsetMs = -100L
		renderer.isEnded() shouldBe true

		holder.offsetMs = 0L
		renderer.isEnded() shouldBe false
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
})
