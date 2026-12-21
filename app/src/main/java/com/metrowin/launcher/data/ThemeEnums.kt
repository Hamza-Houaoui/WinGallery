package com.metrowin.launcher.data

import androidx.annotation.StringRes
import com.metrowin.launcher.R

enum class ThemeStyle(val code: String) { Classic("classic"), Glass("glass"), Droid("droid") }

enum class ThemeMode(val code: String) {
    Dark("dark"),
    Light("light"),
    System("system"),
    Schedule("schedule"),
    Sun("sun");

    companion object {
        fun isDark(
            mode: ThemeMode,
            systemDark: Boolean,
            hour: Int = 0,
            fromHour: Int = 20,
            toHour: Int = 7,
            minuteOfDay: Int = hour * 60,
            sunriseMinute: Int? = null,
            sunsetMinute: Int? = null,
        ): Boolean = when (mode) {
            Dark -> true
            Light -> false
            System -> systemDark
            Schedule, Sun -> if (fromHour == toHour) true
            else if (fromHour < toHour) hour in fromHour until toHour
            else hour >= fromHour || hour < toHour
        }
    }
}

enum class ActionBarStyle(val code: String, @param:StringRes val label: Int) {
    Super("super", R.string.action_bar_super),
    Retro("retro", R.string.action_bar_retro),
    RetroMin("retro_min", R.string.action_bar_retro_min);

    val retro get() = this != Super

    companion object {
        fun fromCode(code: String?) = entries.firstOrNull { it.code == code } ?: Super
    }
}

enum class TileTransition(val code: String, @param:StringRes val label: Int) {
    Flip("flip", R.string.transition_flip),
    Slide("slide", R.string.transition_slide),
    Mixed("mixed", R.string.transition_mixed);
}

data class LauncherSettings(
    val themeMode: ThemeMode = ThemeMode.Dark,
    val themeStyle: ThemeStyle = ThemeStyle.Classic,
    val darkFromHour: Int = 20,
    val darkToHour: Int = 7,
)
