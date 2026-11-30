package com.example.vkweb.media

/** Одно задание от приёма до публикации, включая поиск и восстановление адреса. */
internal class MusicCacheRequests {
    enum class Kind { MANUAL, SELECTION, MY_MUSIC }
    enum class Outcome {
        SAVED, ALREADY, CANCELLED, FAILED;

        fun report(batch: CacheBatch) = when (this) {
            SAVED -> batch.onSaved()
            ALREADY -> batch.onAlready()
            CANCELLED -> batch.onCancelled()
            FAILED -> batch.onFailed()
        }
    }

    inner class Request(val id: String, val cache: Long, val cancellation: Long) {
        @Volatile private var kinds = 0
        val manualRequest: Boolean get() = has(Kind.MANUAL)
        private fun has(kind: Kind) = kinds and (1 shl kind.ordinal) != 0

        private val followers = ArrayList<CacheBatch>()
        private var finished = false

        internal fun join(kind: Kind, batch: CacheBatch?) {
            kinds = kinds or (1 shl kind.ordinal)
            if (batch != null) followers += batch
        }

        fun enabled(selection: Boolean, myMusic: Boolean) =
            manualRequest || selection && has(Kind.SELECTION) || myMusic && has(Kind.MY_MUSIC)

        fun canAttempt(): Boolean = manualRequest || synchronized(this@MusicCacheRequests) {
            (failed[id] ?: 0) < MAX_ATTEMPTS
        }

        fun finish(outcome: Outcome, countFailure: Boolean = false) {
            finishIf(countFailure) { outcome }
        }

        // Проверка режима и завершение атомарны относительно присоединения ручной просьбы.
        fun stopIfIneligible(selection: Boolean, myMusic: Boolean, online: Boolean): Boolean = finishIf {
            when {
                !enabled(selection, myMusic) -> Outcome.CANCELLED
                !online || !canAttempt() -> Outcome.FAILED
                else -> null
            }
        }

        private fun finishIf(countFailure: Boolean = false, check: () -> Outcome?): Boolean {
            val (outcome, observers) = synchronized(this@MusicCacheRequests) {
                if (finished) return true
                val outcome = check() ?: return false
                finished = true
                // Запоздалый итог старого поколения не затрагивает новое задание того же трека.
                if (active[id] === this) {
                    active.remove(id)
                    when {
                        outcome == Outcome.SAVED || outcome == Outcome.ALREADY -> failed.remove(id)
                        countFailure -> failed[id] = (failed[id] ?: 0) + 1
                    }
                }
                outcome to followers.toList().also { followers.clear() }
            }
            observers.forEach(outcome::report)
            return true
        }
    }

    private val active = HashMap<String, Request>()
    private val failed = HashMap<String, Int>()

    @Synchronized
    fun isPending(id: String, cache: Long, cancellation: Long): Boolean =
        active[id]?.let { it.cache == cache && it.cancellation == cancellation } == true

    fun submit(id: String, cache: Long, cancellation: Long, kind: Kind, batch: CacheBatch?): Request? {
        synchronized(this) {
            val existing = active[id]?.takeIf { it.cache == cache && it.cancellation == cancellation }
            if (existing != null) {
                if (kind == Kind.MANUAL && !existing.manualRequest) failed.remove(id)
                existing.join(kind, batch)
                return null
            }
            // Фоновая работа может держать один максимальный список VK. Явные просьбы остаются доступны.
            if (kind == Kind.MANUAL || active.size < MusicPayload.MAX_TRACKS) {
                if (kind == Kind.MANUAL) failed.remove(id)
                return Request(id, cache, cancellation).also {
                    it.join(kind, batch)
                    active[id] = it
                }
            }
        }
        batch?.onFailed()
        return null
    }

    companion object {
        private const val MAX_ATTEMPTS = 2
        val shared = MusicCacheRequests()
    }
}
