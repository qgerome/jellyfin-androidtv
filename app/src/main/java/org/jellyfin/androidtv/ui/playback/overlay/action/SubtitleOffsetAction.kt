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
