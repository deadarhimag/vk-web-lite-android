package com.example.vkweb.media

import java.net.URI

/** Bounded recovery of a read/download operation; never retries a user write action. */
object MusicRecovery {
    const val DEFAULT_PAGE = "https://m.vk.ru/audio"
    class Expired : IllegalStateException("Audio URL expired in queue")
    class HttpFailure(val status: Int, val retryAfter: String? = null) : IllegalStateException("Media request failed: $status")
    fun shouldRefresh(error: Throwable, attempt: Int): Boolean = attempt == 0 &&
        (error is Expired || error is HttpFailure && error.status in setOf(401, 403, 404, 410))
    /** Окна WebView независимы. Не повторяем отвергнутый URL по прежней записи другого окна. */
    internal class RejectedSources(private val capacity: Int = 400) {
        private val rejectedAt = LinkedHashMap<Pair<String, String>, Long>()
        private var retiredBefore = 0L

        @Synchronized
        fun record(id: String, url: String, now: Long) {
            val key = id to url
            rejectedAt[key] = maxOf(rejectedAt.remove(key) ?: 0L, now)
            if (rejectedAt.size > capacity) {
                val oldest = rejectedAt.entries.iterator()
                retiredBefore = maxOf(retiredBefore, oldest.next().value)
                oldest.remove()
            }
        }

        @Synchronized
        fun contains(id: String, url: String, observedAt: Long): Boolean {
            val failedAt = maxOf(rejectedAt[id to url] ?: 0L, retiredBefore)
            return failedAt > 0L && observedAt <= failedAt
        }
    }

    fun page(value: String): String = runCatching {
        val uri = URI(value)
        val host = uri.host.orEmpty().lowercase()
        if (value.length <= 4000 && uri.scheme == "https" && uri.rawUserInfo == null && uri.rawFragment == null &&
            (host == "vk.ru" || host.endsWith(".vk.ru") || host == "vk.com" || host.endsWith(".vk.com"))) value
        else DEFAULT_PAGE
    }.getOrDefault(DEFAULT_PAGE)
    fun isCurrent(cache: Long, cancellation: Long, currentCache: Long, currentCancellation: Long): Boolean =
        cache == currentCache && cancellation == currentCancellation
}
