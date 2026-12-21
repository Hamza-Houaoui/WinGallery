package com.metrowin.launcher.ui.actioncenter

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrowin.launcher.ui.components.MetroText
import com.metrowin.launcher.ui.theme.LocalAccent
import com.metrowin.launcher.ui.theme.LocalMetroColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicInteger

object MetroToast {
    internal data class Message(
        val id: Long,
        val text: String,
        val action: String? = null,
        val onAction: (() -> Unit)? = null,
    )

    private val now = MutableStateFlow<Message?>(null)
    internal val current: StateFlow<Message?> = now
    private val hosts = AtomicInteger()
    private var last = 0L

    fun show(context: Context, text: CharSequence, action: String? = null, onAction: (() -> Unit)? = null) {
        if (hosts.get() == 0) {
            Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()
            return
        }
        synchronized(this) {
            last = maxOf(last + 1, System.currentTimeMillis())
            now.value = Message(last, text.toString(), action, onAction)
        }
    }

    fun show(context: Context, @StringRes id: Int) = show(context, context.getString(id))

    internal fun attach() { hosts.incrementAndGet() }
    internal fun detach() { hosts.decrementAndGet() }
    internal fun clear(id: Long) { now.compareAndSet(now.value?.takeIf { it.id == id }, null) }
}

@Composable
fun MetroToastHost(modifier: Modifier = Modifier) {
    DisposableEffect(Unit) {
        MetroToast.attach()
        onDispose { MetroToast.detach() }
    }
    val message by MetroToast.current.collectAsState()
    LaunchedEffect(message?.id) {
        val id = message?.id ?: return@LaunchedEffect
        delay(3200)
        MetroToast.clear(id)
    }
    val colors = LocalMetroColors.current
    val accent = LocalAccent.current
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        val m = message ?: return@AnimatedVisibility
        Box(
            Modifier
                .fillMaxWidth()
                .background(colors.surface)
                .clickable { MetroToast.clear(m.id) }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MetroText(m.text, color = colors.foreground, size = 15.sp, modifier = Modifier.weight(1f))
                if (m.action != null) {
                    MetroText(
                        m.action,
                        color = accent,
                        size = 15.sp,
                        modifier = Modifier
                            .clickable {
                                m.onAction?.invoke()
                                MetroToast.clear(m.id)
                            }
                            .padding(start = 12.dp),
                    )
                }
            }
        }
    }
}
