package com.metrowin.launcher.ui.gesture

import android.annotation.SuppressLint
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.Composable
import com.metrowin.launcher.ui.anim.Motion
import com.metrowin.launcher.ui.anim.metroTween
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

interface BackDriver {
    suspend fun onProgress(progress: Float, fromRight: Boolean) {}
    fun onCommit()
    fun onCancel() {}
}

suspend fun runBackGesture(events: Flow<BackEventCompat>, driver: BackDriver) {
    try {
        events.collect { driver.onProgress(it.progress, it.swipeEdge == BackEventCompat.EDGE_RIGHT) }
    } catch (cancelled: CancellationException) {
        driver.onCancel()
        throw cancelled
    }
    driver.onCommit()
}

@SuppressLint("NoCollectCallFound")
@Composable
fun BackGestureHandler(driver: () -> BackDriver) {
    PredictiveBackHandler { events -> runBackGesture(events, driver()) }
}

class TurnstileBack(
    private val away: Animatable<Float, AnimationVector1D>,
    private val scope: CoroutineScope,
    private val commit: () -> Unit,
) : BackDriver {
    override suspend fun onProgress(progress: Float, fromRight: Boolean) {
        away.snapTo(progress)
    }

    override fun onCommit() = commit()

    override fun onCancel() {
        scope.launch { away.animateTo(0f, metroTween(220)) }
    }
}
