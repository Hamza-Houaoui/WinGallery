package com.metrowin.launcher.photos

import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.metrowin.launcher.R
import com.metrowin.launcher.ui.actioncenter.MetroToast
import com.metrowin.launcher.ui.components.MetroText

@Composable
fun VideoViewer(
    video: Photo,
    onClose: () -> Unit,
    onShare: (Photo) -> Unit,
    onDelete: (Photo) -> Unit,
    onTelegram: ((Photo) -> Unit)? = null,
    onLocalSend: ((Photo) -> Unit)? = null,
) {
    BackHandler(onBack = onClose)
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            val title = if (video.album.isNotEmpty()) "${video.album} · ${day(PhotoLibrary.dayOf(video))}" else day(PhotoLibrary.dayOf(video))
            MetroText(title, size = 16.sp, color = Color.White, maxLines = 1)
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val controller = MediaController(ctx)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setVideoURI(PhotoReader.videoUriOf(video.id))
                        setOnPreparedListener { mp ->
                            mp.isLooping = false
                            start()
                        }
                        setOnErrorListener { _, _, _ ->
                            MetroToast.show(ctx, "Cannot play video")
                            onClose()
                            true
                        }
                    }
                },
                onRelease = { it.stopPlayback() },
                modifier = Modifier.fillMaxSize(),
            )
        }

        PhotoBar(
            buildList {
                add(BarItem(PhotoIcon.Share, stringResource(R.string.pv_share)) { onShare(video) })
                if (onLocalSend != null) add(BarItem(PhotoIcon.LocalSend, "localsend") { onLocalSend(video) })
                if (onTelegram != null) add(BarItem(PhotoIcon.Telegram, "telegram") { onTelegram(video) })
                add(BarItem(PhotoIcon.Trash, stringResource(R.string.pv_delete)) { onDelete(video); onClose() })
            },
            modifier = Modifier.navigationBarsPadding(),
            veil = 0.85f,
        )
    }
}
