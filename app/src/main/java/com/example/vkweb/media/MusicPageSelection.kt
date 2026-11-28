package com.example.vkweb.media

/** Пока исполняется явный выбор страницы, старое состояние не управляет экраном и уведомлением. */
internal class MusicPageSelection {
    private var id = ""
    private var deadline = 0L

    fun select(trackId: String, now: Long): Boolean {
        if (id == trackId && now < deadline) return false
        id = trackId
        deadline = now + 8_000
        return true
    }

    fun accept(playingTrackId: String, now: Long): Boolean {
        if (id.isEmpty()) return true
        if (now < deadline && playingTrackId != id) return false
        clear()
        return true
    }

    fun clear() {
        id = ""
    }
}
