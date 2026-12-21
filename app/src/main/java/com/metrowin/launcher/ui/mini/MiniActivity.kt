package com.metrowin.launcher.ui.mini

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.metrowin.launcher.ui.actioncenter.MetroToastHost
import com.metrowin.launcher.ui.theme.DefaultAccent
import com.metrowin.launcher.ui.theme.MetroTheme

abstract class MiniActivity : ComponentActivity() {
    @Composable
    protected open fun themeAccent(): Color = DefaultAccent

    @Composable
    protected open fun themeDark(): Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MetroTheme(accent = themeAccent(), dark = themeDark()) {
                Box(Modifier.fillMaxSize()) {
                    Content()
                    MetroToastHost(Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }

    @Composable
    abstract fun Content()
}
