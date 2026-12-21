package com.metrowin.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.metrowin.launcher.ui.anim.metroPress
import com.metrowin.launcher.ui.theme.LocalAccent
import com.metrowin.launcher.ui.theme.LocalMetroColors
import com.metrowin.launcher.ui.theme.LocalReduceMotion
import com.metrowin.launcher.ui.theme.LocalStyle
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** How fast the backdrop of a panorama hub moves compared with the sections. */
const val PANORAMA_BACKDROP_SPEED = 0.25f

val LocalHubHeadings = staticCompositionLocalOf { false }

fun titleRoom(position: Float): Float = (1f - (position - 0.6f) / 0.4f).coerceIn(0f, 1f)

/**
 * Windows Phone Pivot Hub: small uppercase app title on top, huge 96.sp Light tab titles sliding horizontally
 * with a synced accent underline beneath the active tab, and the pager content below.
 */
@Composable
fun ColumnScope.HubPager(
    title: String,
    titles: List<String>,
    pager: PagerState,
    modifier: Modifier = Modifier,
    userScrollEnabled: Boolean = true,
    titleTag: String = "hub:title",
    pagerTag: String = "hub:pager",
    content: @Composable (page: Int) -> Unit,
) {
    val style = LocalStyle.current
    val accent = LocalAccent.current
    val side = 24.dp
    if (!style.isClassic) {
        MetroText(title.lowercase(), size = 62.sp, modifier = Modifier.padding(start = side, top = Spacing.Small).testTag(titleTag))
        PivotHeader(titles, pager, Modifier.padding(start = side, top = 2.dp, bottom = Spacing.Medium), size = 27.sp, color = accent)
        HorizontalPager(pager, modifier.weight(1f).fillMaxWidth().clipToBounds().testTag(pagerTag), beyondViewportPageCount = 0, userScrollEnabled = userScrollEnabled) { content(it) }
        return
    }

    val backdrop = if (LocalReduceMotion.current) 1f else PANORAMA_BACKDROP_SPEED
    val foreground = LocalMetroColors.current.foreground
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val widths = remember(titles) { mutableStateListOf<Int>().apply { repeat(titles.size) { add(0) } } }
    val spacing = with(density) { Spacing.Page.roundToPx() }

    LaunchedEffect(pager, haptic) {
        snapshotFlow { pager.currentPage }
            .drop(1)
            .filter { pager.isScrollInProgress }
            .collect { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    fun leftOf(index: Int): Float {
        var x = 0f
        for (k in 0 until index) x += widths.getOrElse(k) { 0 } + spacing
        return x
    }

    val rawPos = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, (titles.size - 1).coerceAtLeast(0).toFloat())
    val lower = floor(rawPos).toInt().coerceIn(0, (titles.size - 1).coerceAtLeast(0))
    val upper = (lower + 1).coerceAtMost((titles.size - 1).coerceAtLeast(0))
    val fraction = (rawPos - lower).coerceIn(0f, 1f)
    val shift = leftOf(lower) + (leftOf(upper) - leftOf(lower)) * fraction
    val activeWidthPx = lerp(widths.getOrElse(lower) { 0 }.toFloat(), widths.getOrElse(upper) { 0 }.toFloat(), fraction)

    Box(
        modifier.weight(1f).fillMaxWidth().clipToBounds()
            .drawBehind {
                val position = pager.currentPage + pager.currentPageOffsetFraction
                val band = size.width
                val s = -position * band * backdrop
                for (k in 0..titles.size) {
                    val left = s + k * band
                    drawRect(
                        Brush.horizontalGradient(listOf(accent.copy(alpha = if (k % 2 == 0) 0.22f else 0.06f), Color.Transparent), startX = left, endX = left + band),
                        topLeft = Offset(left, 0f),
                        size = androidx.compose.ui.geometry.Size(band, size.height),
                    )
                }
            },
    ) {
        Column(Modifier.fillMaxSize()) {
            // Huge 96.sp Light tab titles + sliding white underline
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = side, top = 4.dp, bottom = Spacing.Medium)
                    .clipToBounds(),
            ) {
                Row(
                    Modifier
                        .wrapContentWidth(Alignment.Start, unbounded = true)
                        .offset { IntOffset(-shift.roundToInt(), 0) },
                    horizontalArrangement = Arrangement.spacedBy(Spacing.Page),
                ) {
                    titles.forEachIndexed { index, tab ->
                        val away = abs(rawPos - index).coerceIn(0f, 1f)
                        MetroText(
                            text = tab.lowercase(Locale.getDefault()),
                            size = 96.sp,
                            weight = FontWeight.Light,
                            maxLines = 1,
                            minScale = 1f,
                            color = foreground.copy(alpha = 1f - (1f - MetroType.PivotIdleAlpha) * away),
                            modifier = Modifier
                                .onSizeChanged { if (index < widths.size) widths[index] = it.width }
                                .semantics { heading(); role = Role.Tab; selected = index == pager.currentPage }
                                .metroPress(onClick = { scope.launch { pager.animateScrollToPage(index) } }),
                        )
                    }
                }
                Box(
                    Modifier
                        .padding(top = 4.dp)
                        .width(with(density) { activeWidthPx.toDp() })
                        .height(3.dp)
                        .background(foreground),
                )
            }

            HorizontalPager(
                pager,
                Modifier.weight(1f).fillMaxWidth().testTag(pagerTag),
                beyondViewportPageCount = 0,
                userScrollEnabled = userScrollEnabled,
            ) { page ->
                content(page)
            }
        }
    }
}
