package com.example.vkweb.messages

import com.example.vkweb.config.SafeUrls

object ReaderPayload {
    fun audioUrlOrEmpty(url: String): String = SafeUrls.audio(url)
}
