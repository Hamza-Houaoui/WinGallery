package com.metrowin.launcher.notes

import com.metrowin.launcher.data.SecureStore

interface NoteCrypt {
    fun encrypt(plain: String): String
    fun decrypt(text: String): String?
}

object KeystoreCrypt : NoteCrypt {
    override fun encrypt(plain: String): String = SecureStore.encrypt(plain).orEmpty()
    override fun decrypt(text: String): String? = SecureStore.decrypt(text)
}
