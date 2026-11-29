package com.example.vkweb.media

/** Автокэш обслуживает одно прослушивание за раз. Повторные состояния одного трека не создают очередь. */
internal class MusicListeningCache {
    private var episode = ""
    private var attempts = 0
    private var workEpisode = ""
    private var running = false
    private var episodeCancellation = 0L
    private var workCancellation = 0L

    fun begin(id: String, enabled: Boolean, playing: Boolean, eligible: Boolean, cancellation: Long = 0L): Boolean {
        if (!enabled || id.isNotEmpty() && episode != id) {
            episode = if (enabled) id else ""
            attempts = 0
            episodeCancellation = cancellation
        }
        if (!enabled || !playing || !eligible || id.isEmpty() || running || attempts >= 2) return false
        attempts++
        workEpisode = episode
        running = true
        workCancellation = cancellation
        return true
    }

    fun finish(cancelled: Boolean = false, currentCancellation: Long = 0L, failed: Boolean = false): Boolean {
        running = false
        if (!cancelled) {
            if (!failed && episode == workEpisode) attempts = 2
            return true
        }
        if (episodeCancellation != workCancellation && episodeCancellation == currentCancellation) return true
        attempts = 2
        return false
    }
}
