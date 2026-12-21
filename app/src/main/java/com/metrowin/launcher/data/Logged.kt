package com.metrowin.launcher.data

import android.util.Log

fun <T> Result<T>.logged(where: String, withMessage: Boolean = true): Result<T> = onFailure {
    if (withMessage) Log.w("WinGallery", "$where: ${it.message}", it)
    else Log.w("WinGallery", "$where: ${it.javaClass.simpleName}")
}
