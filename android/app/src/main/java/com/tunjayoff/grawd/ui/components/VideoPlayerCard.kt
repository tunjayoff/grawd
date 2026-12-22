package com.tunjayoff.grawd.ui.components

import android.content.Context
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.MediaController
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.tunjayoff.grawd.data.RemoteMediaSource
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings

private const val DEFAULT_ASPECT_RATIO = 16f / 9f

@Composable
fun VideoPlayerCard(source: RemoteMediaSource) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    var aspectRatio by remember(source) { mutableFloatStateOf(DEFAULT_ASPECT_RATIO) }
    var failed by remember(source) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black)
            .border(1.dp, palette.border, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (failed) {
            Text(s.couldNotPlayVideo, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
        } else {
            key(source) {
                AndroidView(
                    factory = { context ->
                        RemoteVideoView(
                            context = context,
                            source = source,
                            onAspectRatio = { aspectRatio = it },
                            onFailed = { failed = true },
                        )
                    },
                    onRelease = RemoteVideoView::release,
                    modifier = Modifier.aspectRatio(aspectRatio, matchHeightConstraintsFirst = aspectRatio < DEFAULT_ASPECT_RATIO),
                )
            }
        }
    }
}

/** The platform VideoView accepts only URLs; this one plays a [RemoteMediaSource]. */
private class RemoteVideoView(
    context: Context,
    private val source: RemoteMediaSource,
    private val onAspectRatio: (Float) -> Unit,
    private val onFailed: () -> Unit,
) : SurfaceView(context), SurfaceHolder.Callback, MediaController.MediaPlayerControl {
    private val player = MediaPlayer()
    private val controls = MediaController(context)
    private var prepared = false
    private var released = false

    init {
        holder.addCallback(this)
        controls.setMediaPlayer(this)
        controls.setAnchorView(this)
        setOnClickListener { if (prepared) controls.show() }
        player.setOnVideoSizeChangedListener { _, width, height ->
            if (width > 0 && height > 0) onAspectRatio(width.toFloat() / height)
        }
        player.setOnPreparedListener {
            prepared = true
            it.start()
            controls.show()
        }
        player.setOnErrorListener { _, _, _ ->
            prepared = false
            onFailed()
            true
        }
        player.setDataSource(source)
        player.prepareAsync()
    }

    fun release() {
        released = true
        prepared = false
        controls.hide()
        source.close() // Unblocks a pending read, which release() would otherwise wait for
        player.release()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!released) player.setDisplay(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (!released) player.setDisplay(null)
    }

    override fun start() {
        if (prepared) player.start()
    }

    override fun pause() {
        if (prepared) player.pause()
    }

    override fun getDuration(): Int = if (prepared) player.duration else 0
    override fun getCurrentPosition(): Int = if (prepared) player.currentPosition else 0
    override fun seekTo(positionMs: Int) {
        if (prepared) player.seekTo(positionMs)
    }

    override fun isPlaying(): Boolean = prepared && player.isPlaying
    override fun getBufferPercentage(): Int = 0
    override fun canPause(): Boolean = true
    override fun canSeekBackward(): Boolean = true
    override fun canSeekForward(): Boolean = true
    override fun getAudioSessionId(): Int = if (released) 0 else player.audioSessionId
}
