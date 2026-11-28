package com.example.vkweb.media

/** Автокэш обслуживает одно прослушивание за раз. Повторные состояния одного трека не создают очередь. */
internal class MusicListeningCache {
    private var episode = ""
    private var tried = false
    private var running = false
    private var episodeCancellation = 0L
    private var workCancellation = 0L

    fun begin(id: String, enabled: Boolean, playing: Boolean, eligible: Boolean, cancellation: Long = 0L): Boolean {
        if (!enabled || id.isNotEmpty() && episode != id) {
            episode = if (enabled) id else ""
            tried = false
            episodeCancellation = cancellation
        }
        if (!enabled || !playing || !eligible || id.isEmpty() || running || tried) return false
        tried = true
        running = true
        workCancellation = cancellation
        return true
    }

    fun finish(cancelled: Boolean = false, currentCancellation: Long = 0L): Boolean {
        running = false
        if (!cancelled || episodeCancellation != workCancellation && episodeCancellation == currentCancellation) return true
        tried = true
        return false
    }
}
