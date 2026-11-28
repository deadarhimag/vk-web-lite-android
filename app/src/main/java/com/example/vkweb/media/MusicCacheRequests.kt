package com.example.vkweb.media

/** Просьбы экрана объединяются по треку только в одном поколении кэша и отмены. */
internal class MusicCacheRequests {
    class Request(val cache: Long, val cancellation: Long, val followers: MutableList<CacheBatch>)

    private val active = HashMap<String, Request>()

    fun current(id: String, cache: Long, cancellation: Long): Request? =
        active[id]?.takeIf { it.cache == cache && it.cancellation == cancellation }

    fun start(id: String, cache: Long, cancellation: Long, batch: CacheBatch): Request =
        Request(cache, cancellation, arrayListOf(batch)).also { active[id] = it }

    fun finish(id: String, request: Request): List<CacheBatch> {
        if (active[id] === request) active.remove(id)
        return request.followers
    }
}
