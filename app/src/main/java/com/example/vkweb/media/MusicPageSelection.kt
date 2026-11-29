package com.example.vkweb.media

/** Явный выбор завершается ответом своей попытки или независимым таймером. */
internal class MusicPageSelection(
    private val schedule: (Runnable, Long) -> Unit,
    private val unschedule: (Runnable) -> Unit,
    private val onTimeout: (String) -> Unit,
) {
    private class Attempt(val id: String) {
        val token: String = java.util.UUID.randomUUID().toString()
        lateinit var timeout: Runnable
    }

    private var pending: Attempt? = null
    private var completedToken: String? = null
    val waiting: Boolean get() = pending != null

    fun select(trackId: String): String? {
        if (pending?.id == trackId) return null
        clear()
        val attempt = Attempt(trackId)
        pending = attempt
        attempt.timeout = Runnable {
            if (pending === attempt) {
                pending = null
                onTimeout(attempt.token)
            }
        }
        schedule(attempt.timeout, 8_000)
        return attempt.token
    }

    fun isPending(token: String): Boolean = pending?.token == token

    fun acceptsToken(token: String): Boolean =
        token.isEmpty() || token == pending?.token || token == completedToken

    fun dispatched(token: String) {
        val attempt = pending ?: return
        if (token != attempt.token) return
        clear()
        completedToken = token
    }

    fun clear(): String? {
        val attempt = pending
        pending = null
        if (attempt != null) unschedule(attempt.timeout)
        val token = attempt?.token ?: completedToken
        completedToken = null
        return token
    }
}
