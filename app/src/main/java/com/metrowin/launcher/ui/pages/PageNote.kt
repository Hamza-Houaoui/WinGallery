package com.metrowin.launcher.ui.pages

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.metrowin.launcher.ui.components.MetroText
import com.metrowin.launcher.ui.theme.LocalMetroColors

@Composable
fun PageNote(text: String, modifier: Modifier = Modifier) {
    MetroText(text, size = 16.sp, weight = FontWeight.Normal, color = LocalMetroColors.current.subtle, modifier = modifier)
}
