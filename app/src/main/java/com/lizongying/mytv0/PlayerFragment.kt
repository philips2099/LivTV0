package com.lizongying.mytv0

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION
import androidx.media3.common.Player.REPEAT_MODE_ALL
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.lizongying.mytv0.data.SourceType
import com.lizongying.mytv0.databinding.PlayerBinding
import com.lizongying.mytv0.models.TVModel


class PlayerFragment : Fragment() {
    private var _binding: PlayerBinding? = null
    private val binding get() = _binding!!

    private var player: ExoPlayer? = null

    private var tvModel: TVModel? = null
    private var lastTvId: Int = -1
    private val aspectRatio = 16f / 9f

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val delayHideVolume = 2 * 1000L

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = PlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        updatePlayer()
        (activity as MainActivity).ready(TAG)
    }

    @OptIn(UnstableApi::class)
    fun updatePlayer() {
        if (context == null) {
            Log.e(TAG, "context == null")
            return
        }

        val ctx = requireContext()

        val playerView = binding.playerView

        val renderersFactory = DefaultRenderersFactory(ctx)
        val playerMediaCodecSelector = PlayerMediaCodecSelector()
        renderersFactory.setMediaCodecSelector(playerMediaCodecSelector)
        renderersFactory.setExtensionRendererMode(
            if (SP.softDecode) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        )

        if (player != null) {
            player?.release()
        }

        player = ExoPlayer.Builder(ctx)
            .setRenderersFactory(renderersFactory)
            .build()
        player?.repeatMode = REPEAT_MODE_ALL
        player?.playWhenReady = true
        player?.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val ratio = playerView.measuredWidth.div(playerView.measuredHeight)
                val layoutParams = playerView.layoutParams
                if (ratio < aspectRatio) {
                    layoutParams?.height =
                        (playerView.measuredWidth.div(aspectRatio)).toInt()
                    playerView.layoutParams = layoutParams
                } else if (ratio > aspectRatio) {
                    layoutParams?.width =
                        (playerView.measuredHeight.times(aspectRatio)).toInt()
                    playerView.layoutParams = layoutParams
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                super.onIsPlayingChanged(isPlaying)

                if (tvModel == null) {
                    Log.e(TAG, "tvModel == null")
                    return
                }

                val tv = tvModel!!

                if (isPlaying) {
                    tv.confirmSourceType()
                    tv.confirmVideoIndex()
                    tv.setErrInfo("")
                    tv.retryTimes = 0
                    showDebugInfo(tv)
                } else {
                    Log.i(TAG, "${tv.tv.title} 播放停止")
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    (activity as MainActivity).onPlayEnd()
                }
                super.onPositionDiscontinuity(oldPosition, newPosition, reason)
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)

                if (tvModel == null) {
                    Log.e(TAG, "tvModel == null")
                    return
                }

                val tv = tvModel!!

                val sourceTypeListSize = tv.getSourceTypeListSize()

                if (sourceTypeListSize > 1 && tv.retryTimes < sourceTypeListSize - 1) {
                    tv.retryTimes++
                    tv.nextSourceType()
                    tv.setReady(true)
                    showDebugInfo(tv)
                    Log.i(TAG, "retry url=${tv.videoIndexValue} source=${tv.getSourceTypeCurrent().name} ${tv.retryTimes}/${sourceTypeListSize - 1}")
                } else {
                    if (!tv.isLastVideo()) {
                        tv.nextVideo()
                        tv.setReady(true)
                        showDebugInfo(tv)
                        val url = tv.getVideoUrl()
                        val urlSnippet = url?.let {
                            when {
                                it.length > 21 -> it.substring(7, 21)
                                it.length > 7 -> it.substring(7)
                                else -> it
                            }
                        } ?: ""
                        "正在尝试播放源 ...$urlSnippet...".showToast()
                        Log.i(TAG, "switch to next video url, index=${tv.videoIndexValue}")
                    } else {
                        tv.setErrInfo(R.string.play_error.getString())
                        handler.postDelayed({
                            (activity as MainActivity).next()
                        }, 3000)
                    }
                }
            }
        })

        playerView.player = player
        tvModel?.let {
            play(it)
        }
    }

    @OptIn(UnstableApi::class)
    fun play(tvModel: TVModel) {
        if (_binding == null) return
        this.tvModel = tvModel
        showDebugInfo(tvModel)
        try {
            player?.run {
                var attempts = 0
                val maxAttempts = tvModel.tv.uris.size

                while (attempts < maxAttempts) {
                    attempts++
                    tvModel.getVideoUrl() ?: run {
                        if (tvModel.isLastVideo()) break
                        tvModel.nextVideo()
                        continue
                    }

                    val last = tvModel.isLastVideo()
                    val mediaItem = tvModel.getMediaItem()
                    if (mediaItem == null) {
                        if (last) {
                            tvModel.setErrInfo(R.string.play_error.getString())
                            break
                        }
                        tvModel.nextVideo()
                        continue
                    }
                    val mediaSource = tvModel.getMediaSource()
                    if (mediaSource != null) {
                        setMediaSource(mediaSource)
                    } else {
                        setMediaItem(mediaItem)
                    }
                    prepare()
                    break
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "play exception, index=${tvModel.videoIndexValue}, url=${tvModel.getVideoUrl()}", e)
            tvModel.setErrInfo(R.string.play_error.getString())
        } catch (e: Error) {
            Log.e(TAG, "play error", e)
            tvModel.setErrInfo(R.string.play_error.getString())
        }
    }

    @OptIn(UnstableApi::class)
    class PlayerMediaCodecSelector : MediaCodecSelector {
        override fun getDecoderInfos(
            mimeType: String,
            requiresSecureDecoder: Boolean,
            requiresTunnelingDecoder: Boolean
        ): MutableList<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> {
            val infos = MediaCodecUtil.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            if (mimeType == MimeTypes.VIDEO_H265 && !requiresSecureDecoder && !requiresTunnelingDecoder) {
                if (infos.isNotEmpty()) {
                    val infosNew = infos.find { it.name == "c2.android.hevc.decoder" }
                        ?.let { mutableListOf(it) }
                    if (infosNew != null) {
                        return infosNew
                    }
                }
            }
            return infos
        }
    }

    fun showVolume(visibility: Int) {
        binding.icon.visibility = visibility
        binding.volume.visibility = visibility
        hideVolume()
    }

    fun switchLine() {
        try {
            val b = _binding ?: return
            val tvm = tvModel ?: return
            val tv = tvm.tv
            if (tv.uris.size <= 1) {
                "没有更多线路".showToast()
                return
            }
            val nextIndex = (tvm.videoIndexValue + 1) % tv.uris.size
            b.switchHint.text = "正在切换到线路 ${nextIndex + 1}/${tv.uris.size}"
            b.switchHint.visibility = View.VISIBLE
            handler.removeCallbacks(hideSwitchHintRunnable)
            handler.postDelayed(hideSwitchHintRunnable, 3 * 1000L)
            tvm.nextVideo()
            play(tvm)
        } catch (e: Exception) {
            Log.e(TAG, "switchLine exception", e)
        } catch (e: Error) {
            Log.e(TAG, "switchLine error", e)
        }
    }

    fun setVolumeMax(volume: Int) {
        binding.volume.max = volume
    }

    fun setVolume(progress: Int, volume: Boolean = false) {
        val context = requireContext()
        binding.volume.progress = progress
        binding.icon.setImageDrawable(
            ContextCompat.getDrawable(
                context,
                if (volume) {
                    if (progress > 0) R.drawable.volume_up_24px else R.drawable.volume_off_24px
                } else {
                    R.drawable.light_mode_24px
                }
            )
        )
    }

    fun hideVolume() {
        handler.removeCallbacks(hideVolumeRunnable)
        handler.postDelayed(hideVolumeRunnable, delayHideVolume)
    }

    fun hideVolumeNow() {
        handler.removeCallbacks(hideVolumeRunnable)
        handler.postDelayed(hideVolumeRunnable, 0)
    }

    private val hideVolumeRunnable = Runnable {
        binding.icon.visibility = View.GONE
        binding.volume.visibility = View.GONE
    }

    private val hideDebugInfoRunnable = Runnable {
        _binding?.debugInfo?.visibility = View.GONE
    }

    private val hideSwitchHintRunnable = Runnable {
        _binding?.switchHint?.visibility = View.GONE
    }

    private fun showDebugInfo(tv: TVModel) {
        if (_binding == null || !SP.debugInfo) return
        val sourceType = tv.getSourceTypeCurrent().name
        val lineInfo = "${tv.videoIndexValue + 1}/${tv.tv.uris.size}"
        val retryInfo = if (tv.retryTimes > 0) " 重试${tv.retryTimes}" else ""
        val sb = StringBuilder()
        sb.append(tv.tv.title)
        sb.append("  线路:").append(lineInfo)
        sb.append(" 方式:").append(sourceType)
        sb.append(retryInfo)

        val allUris = tv.getVideoUrls()
        allUris.forEachIndexed { index, u ->
            val urlDisplay = if (u.length > 50) u.take(50) + ".." else u
            if (index == tv.videoIndexValue) {
                sb.append("\n▶ ")
            } else {
                sb.append("\n  ")
            }
            sb.append(index + 1).append(". ").append(urlDisplay)
        }

        binding.debugInfo.text = sb.toString()
        binding.debugInfo.visibility = View.VISIBLE
        handler.removeCallbacks(hideDebugInfoRunnable)
        handler.postDelayed(hideDebugInfoRunnable, 5 * 1000L)
    }

    fun hideDebugInfo() {
        handler.removeCallbacks(hideDebugInfoRunnable)
        _binding?.debugInfo?.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        if (player?.isPlaying == false) {
            player?.prepare()
            player?.play()
        }
    }

    override fun onPause() {
        super.onPause()
        if (player?.isPlaying == true) {
            player?.stop()
        }
    }
/********************************
    override fun onDestroy() {
        super.onDestroy()
        player?.release()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
*************************************/
    override fun onDestroyView() {
        player?.release()
        player = null
        _binding = null
         super.onDestroyView()
    }

    override fun onDestroy() {
        // 已经在 onDestroyView 中释放
        super.onDestroy()
     }
    
    companion object {
        private const val TAG = "PlayerFragment"
    }
}