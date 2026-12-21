package com.metrowin.launcher.ui.mini

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrowin.launcher.ui.components.pageSide
import com.metrowin.launcher.ui.theme.pageBackground

@Composable
fun Modifier.miniPageSide(base: Dp = 20.dp): Modifier = padding(horizontal = pageSide(base))

@Composable
fun MiniFrame(
    modifier: Modifier = Modifier,
    backdrop: @Composable Modifier.() -> Modifier = { pageBackground() },
    ime: Boolean = false,
    panes: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.then(modifier).fillMaxSize().backdrop()) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .then(if (ime) Modifier.imePadding() else Modifier)
                .padding(contentPadding),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}
